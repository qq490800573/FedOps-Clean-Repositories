package com.example.llamacppondevice.manager

import android.content.Context
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.data.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * 모델 다운로드 매니저
 * AIDL 서비스로 쉽게 전환 가능하도록 인터페이스 기반 설계
 */
class ModelDownloadManager(private val context: Context) {

    companion object {
        // 기본 모델 URL - 코드에서 쉽게 수정 가능
        // const val DEFAULT_MODEL_URL = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf"
        const val DEFAULT_MODEL_URL = "https://huggingface.co/z8086486/GCCL-Medical-LLM-Qwen3.5-4B.Q4_K_M-GGUF/resolve/main/GCCL-Medical-LLM-Qwen3.5-4B.Q4_K_M.gguf"
        const val LLM_MIN_FILE_SIZE_BYTES = 1024L * 1024L * 1024L

        private const val MODELS_DIR = "models"
        private const val BUFFER_SIZE = 8192
        private const val SPEED_CALC_INTERVAL_MS = 500
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var isCancelled = false

    /**
     * 모델 저장 디렉토리 가져오기
     */
    fun getModelsDirectory(): File {
        val dir = File(context.filesDir, MODELS_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * 모델 다운로드
     * @param url 다운로드할 모델 URL (null이면 DEFAULT_MODEL_URL 사용)
     * @return Flow<DownloadState> 다운로드 진행 상태
     */
    fun downloadModel(url: String? = null): Flow<DownloadState> = flow {
        isCancelled = false
        val downloadUrl = url?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL_URL

        try {
            emit(DownloadState.Preparing)

            val connection = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 15000
                requestMethod = "GET"
            }

            val totalBytes = connection.contentLengthLong
            if (totalBytes <= 0) {
                emit(DownloadState.Failed("파일 크기를 확인할 수 없습니다"))
                return@flow
            }

            // 파일명 생성
            val fileName = generateFileName(downloadUrl)
            val outputFile = File(getModelsDirectory(), fileName)
            outputFile.parentFile?.mkdirs()
            val tempFile = File(outputFile.parentFile, "$fileName.download")
            if (tempFile.exists()) tempFile.delete()

            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var downloadedBytes = 0L
                    var lastUpdateTime = System.currentTimeMillis()
                    var lastDownloadedBytes = 0L

                    while (true) {
                        if (isCancelled) {
                            tempFile.delete()
                            emit(DownloadState.Cancelled)
                            return@flow
                        }

                        val bytesRead = input.read(buffer)
                        if (bytesRead == -1) break

                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead

                        val currentTime = System.currentTimeMillis()
                        val elapsedTime = currentTime - lastUpdateTime

                        if (elapsedTime >= SPEED_CALC_INTERVAL_MS) {
                            val speed = ((downloadedBytes - lastDownloadedBytes) * 1000 / elapsedTime)
                            val progress = downloadedBytes.toFloat() / totalBytes

                            emit(
                                DownloadState.Downloading(
                                    progress = progress,
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = totalBytes,
                                    speedBytesPerSec = speed
                                )
                            )

                            lastUpdateTime = currentTime
                            lastDownloadedBytes = downloadedBytes
                        }
                    }

                    // 최종 진행률 업데이트
                    emit(
                        DownloadState.Downloading(
                            progress = 1.0f,
                            downloadedBytes = downloadedBytes,
                            totalBytes = totalBytes,
                            speedBytesPerSec = 0
                        )
                    )
                }
            }

            connection.disconnect()

            if (!isValidDownloadedModel(tempFile)) {
                tempFile.delete()
                emit(DownloadState.Failed("모델 파일 무결성 검사 실패(손상/미완료 파일)"))
                return@flow
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            // 다운로드 완료 - ModelInfo 생성
            val modelInfo = ModelInfo(
                id = UUID.randomUUID().toString(),
                name = fileName,
                filePath = outputFile.absolutePath,
                fileSize = outputFile.length(),
                downloadedAt = System.currentTimeMillis(),
                sourceUrl = downloadUrl
            )

            emit(DownloadState.Success(modelInfo))

        } catch (e: Exception) {
            emit(DownloadState.Failed(e.message ?: "알 수 없는 오류가 발생했습니다"))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 다운로드 취소
     */
    fun cancelDownload() {
        isCancelled = true
    }

    /**
     * URL에서 파일명 생성
     */
    private fun generateFileName(url: String): String {
        val urlFileName = url.substringAfterLast("/").takeIf { it.endsWith(".gguf") }
        return urlFileName ?: "model_${System.currentTimeMillis()}.gguf"
    }

    private fun isValidDownloadedModel(file: File): Boolean {
        if (!file.exists() || file.length() < LLM_MIN_FILE_SIZE_BYTES) {
            return false
        }
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 && header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }

    /**
     * 다운로드 속도를 읽기 쉬운 형식으로 변환
     */
    fun formatSpeed(bytesPerSec: Long): String {
        val kbps = bytesPerSec / 1024.0
        val mbps = kbps / 1024.0

        return when {
            mbps >= 1.0 -> String.format("%.2f MB/s", mbps)
            kbps >= 1.0 -> String.format("%.2f KB/s", kbps)
            else -> "$bytesPerSec B/s"
        }
    }
}

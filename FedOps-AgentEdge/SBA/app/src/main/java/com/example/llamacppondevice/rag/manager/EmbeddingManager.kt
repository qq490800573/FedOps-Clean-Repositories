package com.example.llamacppondevice.rag.manager

import android.content.Context
import android.util.Log
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.manager.ModelPersistenceManager
import com.example.llamacppondevice.rag.RagConfig
import com.example.llamacppondevice.rag.data.EmbeddingModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * 임베딩 모델 관리자
 * llama.cpp를 사용하여 임베딩 벡터 생성
 */
class EmbeddingManager(private val context: Context) {

    private val modelInfo = EmbeddingModel.ALL_MINILM_L6_V2
    private val persistenceManager = ModelPersistenceManager(context)
    private val modelFile: File
        get() = File(context.filesDir, "models/embeddings/${modelInfo.fileName}")

    @Volatile
    private var isModelLoaded = false
    private var refCount = 0
    private val modelLock = Mutex()
    private var keepAliveJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val managerId = nextManagerId.getAndIncrement()

    companion object {
        private const val TAG = "EmbeddingManager"
        private const val KEEP_ALIVE_MS = 90_000L
        private val instances = mutableListOf<WeakReference<EmbeddingManager>>()
        private val sharedByPackage = mutableMapOf<String, WeakReference<EmbeddingManager>>()
        private val nextManagerId = AtomicInteger(1)
        private val accessBlockLock = Any()
        @Volatile
        private var accessBlocked = false
        @Volatile
        private var accessBlockReason: String? = null
        @Volatile
        private var accessBlockOwner: String? = null

        init {
            System.loadLibrary("ai-chat")
        }

        data class AccessBlockState(
            val blocked: Boolean,
            val reason: String?,
            val owner: String?,
        )

        fun blockEmbeddingAccess(reason: String, owner: String) {
            synchronized(accessBlockLock) {
                accessBlocked = true
                accessBlockReason = reason
                accessBlockOwner = owner
            }
            Log.w(TAG, "Embedding access blocked: reason=$reason owner=$owner")
        }

        fun unblockEmbeddingAccess(owner: String) {
            val cleared = synchronized(accessBlockLock) {
                if (!accessBlocked) {
                    false
                } else if (accessBlockOwner != null && accessBlockOwner != owner) {
                    false
                } else {
                    accessBlocked = false
                    accessBlockReason = null
                    accessBlockOwner = null
                    true
                }
            }
            if (cleared) {
                Log.i(TAG, "Embedding access unblocked by owner=$owner")
            } else {
                Log.w(TAG, "Ignoring embedding access unblock from owner=$owner currentOwner=$accessBlockOwner")
            }
        }

        fun getAccessBlockState(): AccessBlockState =
            synchronized(accessBlockLock) {
                AccessBlockState(
                    blocked = accessBlocked,
                    reason = accessBlockReason,
                    owner = accessBlockOwner,
                )
            }

        fun requestUnloadAll(reason: String = "global_request") {
            synchronized(instances) {
                val itr = instances.iterator()
                while (itr.hasNext()) {
                    val inst = itr.next().get()
                    if (inst == null) {
                        itr.remove()
                    } else {
                        inst.unloadModel(reason)
                    }
                }
            }
        }

        suspend fun unloadAllNow(reason: String = "global_request") {
            val liveInstances = mutableListOf<EmbeddingManager>()
            synchronized(instances) {
                val itr = instances.iterator()
                while (itr.hasNext()) {
                    val inst = itr.next().get()
                    if (inst == null) {
                        itr.remove()
                    } else {
                        liveInstances += inst
                    }
                }
            }
            liveInstances.forEach { manager ->
                manager.unloadModelNow(reason)
            }
        }

        fun getShared(context: Context): EmbeddingManager {
            val appContext = context.applicationContext
            val key = appContext.packageName
            synchronized(sharedByPackage) {
                val existing = sharedByPackage[key]?.get()
                if (existing != null) return existing
                return EmbeddingManager(appContext).also { created ->
                    sharedByPackage[key] = WeakReference(created)
                }
            }
        }
    }

    init {
        synchronized(instances) {
            instances.add(WeakReference(this))
        }
    }

    /**
     * 네이티브 함수: 임베딩 모델 로드
     */
    private external fun loadEmbeddingModelNative(modelPath: String, maxTokens: Int): Boolean

    /**
     * 네이티브 함수: 임베딩 추출
     */
    private external fun getEmbeddingNative(text: String): FloatArray?

    /**
     * 네이티브 함수: 임베딩 모델 언로드
     */
    private external fun unloadEmbeddingModelNative()

    /**
     * 모델이 다운로드되어 있는지 확인
     */
    fun isModelDownloaded(): Boolean {
        // 파일이 존재하고, 최소 크기(400MB) 이상인지 확인
        return modelFile.exists() && modelFile.length() >= RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES
    }

    fun isModelLoaded(): Boolean = isModelLoaded

    fun restoreModelIfAvailable(): Boolean {
        return persistenceManager.restoreEmbeddingModelIfMissing(modelFile)
    }

    fun ensureModelBackupIfPresent(): Boolean {
        return persistenceManager.ensureEmbeddingBackup(modelFile, modelInfo.downloadUrl)
    }

    fun modelFileForState(): File = modelFile

    private fun ensureAccessAllowed(operation: String) {
        val state = getAccessBlockState()
        if (state.blocked) {
            val reason = state.reason ?: "Embedding access blocked"
            val owner = state.owner ?: "unknown"
            Log.w(TAG, "Embedding access denied (mgr=$managerId, op=$operation, owner=$owner, reason=$reason)")
            throw IllegalStateException("Embedding access blocked by $owner: $reason")
        }
    }

    /**
     * 임베딩 모델 다운로드
     */
    fun downloadEmbeddingModel(): Flow<DownloadState> = flow {
        try {
            emit(DownloadState.Preparing)

            // 모델 로딩 안정성을 위해 다운로드는 내부 filesDir에 저장한다.
            modelFile.parentFile?.mkdirs()
            val tempFile = File(modelFile.parentFile, "${modelFile.name}.download")
            if (tempFile.exists()) tempFile.delete()

            val url = URL(modelInfo.downloadUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connect()

            val fileLength = connection.contentLength.toLong()
            val input = connection.inputStream
            val output = FileOutputStream(tempFile)

            val buffer = ByteArray(8192)
            var bytesRead: Int
            var totalBytesRead = 0L

            while (input.read(buffer).also { bytesRead = it } != -1) {
                output.write(buffer, 0, bytesRead)
                totalBytesRead += bytesRead

                val progress = if (fileLength > 0) {
                    (totalBytesRead.toFloat() / fileLength)
                } else {
                    0f
                }

                emit(DownloadState.Downloading(
                    progress = progress,
                    downloadedBytes = totalBytesRead,
                    totalBytes = fileLength
                ))
            }

            output.flush()
            output.close()
            input.close()

            if (!isValidEmbeddingFile(tempFile)) {
                tempFile.delete()
                emit(DownloadState.Failed("임베딩 모델 파일 무결성 검사 실패(손상/미완료 파일)"))
                return@flow
            }
            if (modelFile.exists()) modelFile.delete()
            if (!tempFile.renameTo(modelFile)) {
                tempFile.copyTo(modelFile, overwrite = true)
                tempFile.delete()
            }

            Log.i(TAG, "Embedding model downloaded: ${modelFile.absolutePath}")

            emit(DownloadState.Success(
                com.example.llamacppondevice.data.ModelInfo(
                    id = modelInfo.name,
                    name = modelInfo.name,
                    filePath = modelFile.absolutePath,
                    fileSize = modelFile.length(),
                    downloadedAt = System.currentTimeMillis(),
                    sourceUrl = modelInfo.downloadUrl
                )
            ))

        } catch (e: Exception) {
            Log.e(TAG, "Failed to download embedding model", e)
            emit(DownloadState.Failed(e.message ?: "다운로드 실패"))
        }
    }

    /**
     * 임베딩 모델 로드
     */
    suspend fun loadModel(): Boolean = withContext(Dispatchers.IO) {
        modelLock.withLock {
            ensureAccessAllowed("loadModel")
            if (isModelLoaded) {
                Log.i(TAG, "Embedding model already loaded (mgr=$managerId)")
                return@withContext true
            }

            if (!isModelDownloaded()) {
                restoreModelIfAvailable()
            }

            if (!isModelDownloaded()) {
                Log.e(TAG, "Embedding model file not found: ${modelFile.absolutePath}")
                return@withContext false
            }

            try {
                Log.i(TAG, "Loading embedding model (mgr=$managerId): ${modelFile.absolutePath}")
                val result = loadEmbeddingModelNative(
                    modelFile.absolutePath,
                    RagConfig.CHUNK_TOKEN_SIZE
                )

                if (result) {
                    isModelLoaded = true
                    Log.i(TAG, "Embedding model loaded successfully (mgr=$managerId)")
                } else {
                    Log.e(TAG, "Failed to load embedding model (mgr=$managerId)")
                }

                result
            } catch (e: Exception) {
                Log.e(TAG, "Error loading embedding model", e)
                false
            }
        }
    }

    /**
     * 텍스트를 임베딩 벡터로 변환
     * @param text 입력 텍스트
     * @return 임베딩 벡터
     */
    suspend fun getEmbedding(text: String): FloatArray = withContext(Dispatchers.IO) {
        ensureAccessAllowed("getEmbedding")
        if (!isModelLoaded) {
            throw IllegalStateException("Embedding model not loaded")
        }

        if (text.isBlank()) {
            return@withContext FloatArray(modelInfo.embeddingDimension)
        }

        try {
            val embedding = getEmbeddingNative(text)

            if (embedding == null) {
                Log.e(TAG, "Failed to get embedding for text: ${text.take(50)}...")
                return@withContext FloatArray(modelInfo.embeddingDimension)
            }

            if (embedding.size != modelInfo.embeddingDimension) {
                Log.w(TAG, "Unexpected embedding dimension (mgr=$managerId): ${embedding.size}, expected: ${modelInfo.embeddingDimension}")
            }

            adaptEmbeddingDimension(embedding, modelInfo.embeddingDimension)
        } catch (e: Exception) {
            Log.e(TAG, "Error getting embedding", e)
            FloatArray(modelInfo.embeddingDimension)
        }
    }

    /**
     * 임베딩 모델 언로드
     */
    fun unloadModel(reason: String = "manual") {
        scope.launch {
            modelLock.withLock {
                unloadModelInternal(reason)
            }
        }
    }

    suspend fun unloadModelNow(reason: String = "manual") = withContext(Dispatchers.IO) {
        modelLock.withLock {
            keepAliveJob?.cancel()
            keepAliveJob = null
            if (refCount > 0) {
                Log.w(TAG, "Forcing embedding unload with refCount=$refCount (mgr=$managerId, reason=$reason)")
                refCount = 0
            }
            unloadModelInternal(reason)
        }
    }

    suspend fun <T> withModelLoaded(block: suspend () -> T): T {
        modelLock.withLock {
            ensureAccessAllowed("withModelLoaded")
            keepAliveJob?.cancel()
            keepAliveJob = null
            if (!isModelLoaded) {
                if (!isModelDownloaded()) {
                    restoreModelIfAvailable()
                }
                if (!isModelDownloaded()) {
                    throw IllegalStateException("Embedding model not downloaded")
                }
                if (!loadEmbeddingModelNative(
                        modelFile.absolutePath,
                        RagConfig.CHUNK_TOKEN_SIZE
                    )) {
                    throw IllegalStateException("Failed to load embedding model")
                }
                isModelLoaded = true
                Log.i(TAG, "Embedding model loaded successfully (mgr=$managerId)")
            }
            refCount++
            Log.d(TAG, "withModelLoaded enter (mgr=$managerId, refCount=$refCount)")
        }

        return try {
            block()
        } finally {
            modelLock.withLock {
                refCount = (refCount - 1).coerceAtLeast(0)
                if (refCount == 0) {
                    keepAliveJob?.cancel()
                    val unloadAt = System.currentTimeMillis() + KEEP_ALIVE_MS
                    Log.d(TAG, "Scheduling embedding unload (mgr=$managerId) in ${KEEP_ALIVE_MS}ms at=$unloadAt")
                    keepAliveJob = scope.launch {
                        delay(KEEP_ALIVE_MS)
                        modelLock.withLock {
                            if (refCount == 0) {
                                unloadModelInternal("idle_timeout")
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 임베딩 모델 파일 삭제
     */
    fun deleteModel(): Boolean {
        return try {
            // 먼저 모델 언로드
            unloadModel("delete_model")

            // 파일 삭제
            if (modelFile.exists()) {
                val deleted = modelFile.delete()
                val backupDeleted = persistenceManager.deleteEmbeddingBackup()
                if (deleted) {
                    Log.i(TAG, "Embedding model file deleted: ${modelFile.absolutePath}")
                } else {
                    Log.e(TAG, "Failed to delete embedding model file")
                }
                deleted && backupDeleted
            } else {
                persistenceManager.deleteEmbeddingBackup()
                Log.w(TAG, "Embedding model file does not exist")
                true // 이미 없으면 성공으로 간주
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting embedding model", e)
            false
        }
    }

    /**
     * 리소스 정리
     */
    fun destroy() {
        scope.cancel()
        unloadModel("destroy")
    }

    private fun unloadModelInternal(reason: String) {
        if (!isModelLoaded) return
        try {
            unloadEmbeddingModelNative()
            isModelLoaded = false
            Log.i(TAG, "Embedding model unloaded (mgr=$managerId, reason=$reason)")
        } catch (e: Exception) {
            Log.e(TAG, "Error unloading embedding model", e)
        }
    }

    private fun adaptEmbeddingDimension(raw: FloatArray, targetDim: Int): FloatArray {
        if (raw.size == targetDim) return raw
        if (raw.size < targetDim) {
            val out = FloatArray(targetDim)
            raw.copyInto(out, endIndex = raw.size)
            return out
        }

        // rag.sqlite(384) 호환: native output(예: 1024)의 앞쪽 targetDim만 사용 후 L2 normalize
        val out = raw.copyOf(targetDim)
        var normSq = 0f
        for (v in out) {
            normSq += v * v
        }
        val norm = sqrt(normSq)
        if (norm > 0f) {
            for (i in out.indices) {
                out[i] /= norm
            }
        }
        return out
    }

    private fun isValidEmbeddingFile(file: File): Boolean {
        if (!file.exists() || file.length() < RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES) return false
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                input.read(header) == 4 &&
                    header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }
}

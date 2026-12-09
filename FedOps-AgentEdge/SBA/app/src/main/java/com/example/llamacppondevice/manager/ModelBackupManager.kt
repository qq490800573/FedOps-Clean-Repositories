package com.example.llamacppondevice.manager

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.example.llamacppondevice.rag.RagConfig
import com.example.llamacppondevice.rag.manager.RagManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

class ModelBackupManager(
    private val context: Context,
    private val modelStorageManager: ModelStorageManager,
    private val ragManager: RagManager
) {
    companion object {
        private const val TAG = "ModelBackupManager"
        private const val ARTIFACT_LLM = "llm"
        private const val ARTIFACT_EMBEDDING = "embedding"
        private const val ARTIFACT_ALL = "all"
        private const val STORE_ROOT = "CCLOnDeviceAgent"
        private const val STORE_MODELS_DIR = "models"
        private const val MANIFEST_FILE = "models_manifest.json"
        private const val BUFFER_SIZE = 1024 * 1024

        const val DEFAULT_BACKUP_URI = "default://Download/CCLOnDeviceAgent/models"
    }

    data class TaskResult(val success: Boolean, val message: String)

    fun getStateJson(treeUriString: String?): String {
        val root = JSONObject()
        val defaultSelected = treeUriString == DEFAULT_BACKUP_URI
        val allFilesAccess = Environment.isExternalStorageManager()
        val folder = resolveFolder(treeUriString, create = false)
        root.put("defaultPath", "Download/CCLOnDeviceAgent/models")
        root.put("defaultUri", DEFAULT_BACKUP_URI)
        root.put("allFilesAccess", allFilesAccess)
        root.put("defaultSelected", defaultSelected)
        root.put("requiresAllFilesAccess", defaultSelected && !allFilesAccess)
        root.put("selected", !treeUriString.isNullOrBlank())
        root.put("uri", treeUriString ?: "")
        if (folder == null) {
            root.put("available", defaultSelected && allFilesAccess)
            root.put("folderName", if (defaultSelected) "Download/CCLOnDeviceAgent/models" else "")
            root.put("llmBackupCount", 0)
            root.put("embeddingBackupPresent", false)
            if (defaultSelected && !allFilesAccess) {
                root.put("error", "기본 Download 백업 폴더를 사용하려면 엔진 앱의 모든 파일 접근 권한을 허용해야 합니다.")
            }
            return root.toString()
        }

        val children = listBackupFiles(folder)
        val llmFiles = children.filter { child ->
            val name = child.name
            name.endsWith(".gguf", ignoreCase = true) &&
                !name.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true)
        }
        val embedding = children.firstOrNull {
            it.name.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true)
        }
        root.put("available", canRead(folder) && canWrite(folder))
        root.put("folderName", folderName(folder))
        root.put("llmBackupCount", llmFiles.size)
        root.put("llmBackupFiles", JSONArray(llmFiles.map { it.name }))
        root.put("embeddingBackupPresent", embedding != null)
        root.put("embeddingBackupFile", embedding?.name ?: JSONObject.NULL)
        return root.toString()
    }

    suspend fun backupTo(treeUriString: String, artifactType: String, onProgress: (Int, String) -> Unit): TaskResult {
        val folder = resolveFolder(treeUriString, create = true)
            ?: return TaskResult(false, "백업 폴더에 접근할 수 없습니다. 폴더를 다시 선택하세요.")
        if (!canWrite(folder)) {
            return TaskResult(false, "선택한 백업 폴더에 쓸 권한이 없습니다.")
        }

        val artifacts = collectInternalArtifacts(artifactType)
        if (artifacts.isEmpty()) {
            return TaskResult(false, "백업할 모델 파일이 없습니다.")
        }

        val totalBytes = artifacts.sumOf { it.file.length().coerceAtLeast(0L) }.coerceAtLeast(1L)
        var copiedBytes = 0L
        val manifestItems = JSONArray()
        artifacts.forEach { artifact ->
            onProgress(((copiedBytes * 100) / totalBytes).toInt(), "백업 중: ${artifact.file.name}")
            copyFileToBackupFolder(artifact.file, folder, artifact.file.name) { delta ->
                copiedBytes += delta
                onProgress(((copiedBytes * 100) / totalBytes).toInt().coerceIn(0, 99), "백업 중: ${artifact.file.name}")
            }
            manifestItems.put(
                JSONObject()
                    .put("type", artifact.type)
                    .put("fileName", artifact.file.name)
                    .put("sizeBytes", artifact.file.length())
                    .put("sha256", sha256(artifact.file))
                    .put("updatedAtEpochMs", System.currentTimeMillis())
            )
        }
        writeManifest(folder, manifestItems)
        onProgress(100, "백업 완료")
        return TaskResult(true, "백업 완료: ${artifacts.size}개 파일")
    }

    suspend fun restoreFrom(treeUriString: String, artifactType: String, onProgress: (Int, String) -> Unit): TaskResult {
        val folder = resolveFolder(treeUriString, create = false)
            ?: return TaskResult(false, "백업 폴더에 접근할 수 없습니다. 폴더를 다시 선택하세요.")
        if (!canRead(folder)) {
            return TaskResult(false, "선택한 백업 폴더를 읽을 권한이 없습니다.")
        }

        val artifacts = collectBackupArtifacts(folder, artifactType)
        if (artifacts.isEmpty()) {
            return TaskResult(false, "복구할 백업 모델 파일이 없습니다.")
        }

        val totalBytes = artifacts.sumOf { it.length.coerceAtLeast(0L) }.coerceAtLeast(1L)
        var copiedBytes = 0L
        artifacts.forEach { artifact ->
            val fileName = artifact.name
            val target = if (fileName.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true)) {
                ragManager.getEmbeddingModelFileForState()
            } else {
                File(context.filesDir, "models/$fileName")
            }
            onProgress(((copiedBytes * 100) / totalBytes).toInt(), "복구 중: $fileName")
            copyBackupArtifactToFile(artifact, target) { delta ->
                copiedBytes += delta
                onProgress(((copiedBytes * 100) / totalBytes).toInt().coerceIn(0, 99), "복구 중: $fileName")
            }
        }
        modelStorageManager.scanModelsFromDisk()
        if (modelStorageManager.currentModel.value == null) {
            modelStorageManager.models.value.firstOrNull()?.let { model ->
                modelStorageManager.setCurrentModel(model.id)
            }
        }
        onProgress(100, "복구 완료")
        return TaskResult(true, "복구 완료: ${artifacts.size}개 파일")
    }

    private fun resolveFolder(treeUriString: String?, create: Boolean): BackupFolder? {
        if (treeUriString.isNullOrBlank()) return null
        if (treeUriString == DEFAULT_BACKUP_URI) {
            if (!Environment.isExternalStorageManager()) return null
            val folder = defaultBackupFolderFile()
            return runCatching {
                if (create && !folder.exists() && !folder.mkdirs()) return null
                if (folder.exists() && folder.isDirectory) BackupFolder.Direct(folder) else null
            }.getOrElse { t ->
                Log.w(TAG, "Failed to resolve default backup folder: ${folder.absolutePath}", t)
                null
            }
        }
        return runCatching {
            DocumentFile.fromTreeUri(context, Uri.parse(treeUriString))
                ?.takeIf { it.exists() && it.isDirectory }
                ?.let { BackupFolder.Saf(it) }
        }.getOrElse { t ->
            Log.w(TAG, "Failed to resolve backup folder: $treeUriString", t)
            null
        }
    }

    private fun collectInternalArtifacts(artifactType: String): List<InternalArtifact> {
        val normalized = artifactType.lowercase(Locale.US)
        val result = mutableListOf<InternalArtifact>()
        if (normalized == ARTIFACT_LLM || normalized == ARTIFACT_ALL) {
            val modelsDir = File(context.filesDir, "models")
            modelsDir.listFiles()
                ?.filter { it.isFile && it.extension.equals("gguf", ignoreCase = true) }
                ?.filter { !it.name.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true) }
                ?.forEach { result += InternalArtifact(ARTIFACT_LLM, it) }
        }
        if (normalized == ARTIFACT_EMBEDDING || normalized == ARTIFACT_ALL) {
            val embeddingFile = ragManager.getEmbeddingModelFileForState()
            if (embeddingFile.exists() && embeddingFile.isFile) {
                result += InternalArtifact(ARTIFACT_EMBEDDING, embeddingFile)
            }
        }
        return result.distinctBy { it.file.absolutePath }
    }

    private fun collectBackupArtifacts(folder: BackupFolder, artifactType: String): List<BackupArtifact> {
        val normalized = artifactType.lowercase(Locale.US)
        return listBackupFiles(folder).filter { child ->
            val name = child.name
            when (normalized) {
                ARTIFACT_LLM -> name.endsWith(".gguf", ignoreCase = true) &&
                    !name.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true)
                ARTIFACT_EMBEDDING -> name.equals(RagConfig.EMBEDDING_MODEL_FILE, ignoreCase = true)
                else -> name.endsWith(".gguf", ignoreCase = true)
            }
        }
    }

    private fun defaultBackupFolderFile(): File {
        return File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "$STORE_ROOT/$STORE_MODELS_DIR"
        )
    }

    private fun folderName(folder: BackupFolder): String = when (folder) {
        is BackupFolder.Saf -> folder.folder.name ?: ""
        is BackupFolder.Direct -> folder.folder.absolutePath
    }

    private fun canRead(folder: BackupFolder): Boolean = when (folder) {
        is BackupFolder.Saf -> folder.folder.canRead()
        is BackupFolder.Direct -> folder.folder.canRead()
    }

    private fun canWrite(folder: BackupFolder): Boolean = when (folder) {
        is BackupFolder.Saf -> folder.folder.canWrite()
        is BackupFolder.Direct -> folder.folder.canWrite()
    }

    private fun listBackupFiles(folder: BackupFolder): List<BackupArtifact> = when (folder) {
        is BackupFolder.Saf -> folder.folder.listFiles()
            .filter { it.isFile && it.name != null }
            .map { BackupArtifact(name = it.name.orEmpty(), length = it.length(), documentFile = it) }
        is BackupFolder.Direct -> folder.folder.listFiles()
            ?.filter { it.isFile }
            ?.map { BackupArtifact(name = it.name, length = it.length(), file = it) }
            .orEmpty()
    }

    private fun copyFileToBackupFolder(
        source: File,
        folder: BackupFolder,
        fileName: String,
        onBytes: (Long) -> Unit
    ) {
        when (folder) {
            is BackupFolder.Saf -> copyFileToDocument(source, folder.folder, fileName, onBytes)
            is BackupFolder.Direct -> copyFileAtomic(source, File(folder.folder, fileName), onBytes)
        }
    }

    private fun copyBackupArtifactToFile(source: BackupArtifact, target: File, onBytes: (Long) -> Unit) {
        source.documentFile?.let {
            copyDocumentToFile(it, target, onBytes)
            return
        }
        source.file?.let {
            copyFileAtomic(it, target, onBytes)
            return
        }
        error("백업 파일을 열 수 없습니다: ${source.name}")
    }

    private fun copyFileToDocument(source: File, folder: DocumentFile, fileName: String, onBytes: (Long) -> Unit) {
        folder.findFile(fileName)?.delete()
        val target = folder.createFile("application/octet-stream", fileName)
            ?: error("백업 파일을 생성할 수 없습니다: $fileName")
        context.contentResolver.openOutputStream(target.uri, "w")?.use { output ->
            FileInputStream(source).use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
                output.flush()
            }
        } ?: error("백업 파일을 열 수 없습니다: $fileName")
    }

    private fun copyDocumentToFile(source: DocumentFile, target: File, onBytes: (Long) -> Unit) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.restore.${UUID.randomUUID()}.tmp")
        context.contentResolver.openInputStream(source.uri)?.use { input ->
            FileOutputStream(tmp).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
                output.fd.sync()
            }
        } ?: error("백업 파일을 열 수 없습니다: ${source.name}")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun copyFileAtomic(source: File, target: File, onBytes: (Long) -> Unit) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        FileInputStream(source).use { input ->
            FileOutputStream(tmp).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
                output.fd.sync()
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun writeManifest(folder: BackupFolder, artifacts: JSONArray) {
        val root = JSONObject()
            .put("version", 1)
            .put("updatedAtEpochMs", System.currentTimeMillis())
            .put("artifacts", artifacts)
        when (folder) {
            is BackupFolder.Saf -> {
                folder.folder.findFile(MANIFEST_FILE)?.delete()
                val manifest = folder.folder.createFile("application/json", MANIFEST_FILE)
                    ?: error("manifest 파일을 생성할 수 없습니다")
                context.contentResolver.openOutputStream(manifest.uri, "w")?.use { output ->
                    output.write(root.toString(2).toByteArray(Charsets.UTF_8))
                    output.flush()
                } ?: error("manifest 파일을 열 수 없습니다")
            }
            is BackupFolder.Direct -> {
                val file = File(folder.folder, MANIFEST_FILE)
                val tmp = File(folder.folder, "$MANIFEST_FILE.tmp")
                tmp.writeText(root.toString(2))
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            String.format(Locale.US, "%02x", byte.toInt() and 0xff)
        }
    }

    private sealed class BackupFolder {
        data class Saf(val folder: DocumentFile) : BackupFolder()
        data class Direct(val folder: File) : BackupFolder()
    }

    private data class BackupArtifact(
        val name: String,
        val length: Long,
        val documentFile: DocumentFile? = null,
        val file: File? = null
    )

    private data class InternalArtifact(val type: String, val file: File)
}

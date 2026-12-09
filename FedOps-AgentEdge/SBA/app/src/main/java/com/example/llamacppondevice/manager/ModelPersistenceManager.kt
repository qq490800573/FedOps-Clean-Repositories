package com.example.llamacppondevice.manager

import android.content.Context
import android.os.Environment
import android.util.Log
import com.example.llamacppondevice.rag.RagConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Keeps a second copy of downloaded model artifacts outside app-private filesDir.
 *
 * filesDir remains the runtime/cache location used by llama.cpp. The preservation store is
 * best-effort shared storage so a normal app update keeps data, and an uninstall/reinstall can
 * restore from the shared copy when Android storage policy allows access to it.
 */
class ModelPersistenceManager(private val context: Context) {

    companion object {
        private const val TAG = "ModelPersistence"
        private const val STORE_ROOT = "CCLOnDeviceAgent"
        private const val STORE_MODELS_DIR = "models"
        private const val MANIFEST_FILE = "models_manifest.json"
        private const val TYPE_LLM = "llm"
        private const val TYPE_EMBEDDING = "embedding"
        private const val BUFFER_SIZE = 1024 * 1024
    }

    private val appContext = context.applicationContext

    fun getLlmPreservedDownloadFile(fileName: String): File? {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) return null
        return resolveWritableStoreDir(create = true)?.let { File(it, fileName) }
    }

    fun getEmbeddingPreservedDownloadFile(): File? =
        resolveWritableStoreDir(create = true)?.let { File(it, RagConfig.EMBEDDING_MODEL_FILE) }

    fun commitLlmPreservedModel(preservedFile: File, sourceUrl: String? = null): Boolean {
        if (!isValidGguf(preservedFile, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip LLM manifest commit; invalid file=${preservedFile.absolutePath}")
            return false
        }
        return backupArtifact(TYPE_LLM, preservedFile, sourceUrl)
    }

    fun commitEmbeddingPreservedModel(
        preservedFile: File,
        sourceUrl: String? = RagConfig.EMBEDDING_MODEL_URL
    ): Boolean {
        if (!isValidGguf(preservedFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip embedding manifest commit; invalid file=${preservedFile.absolutePath}")
            return false
        }
        return backupArtifact(TYPE_EMBEDDING, preservedFile, sourceUrl)
    }

    fun ensureLlmBackup(modelFile: File, sourceUrl: String? = null): Boolean {
        if (!isValidGguf(modelFile, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
            return false
        }
        val store = resolveWritableStoreDir(create = true) ?: return false
        val backupFile = File(store, modelFile.name)
        val entry = findManifestEntry(store, TYPE_LLM, modelFile.name)
        if (entry != null &&
            backupFile.exists() &&
            backupFile.length() == modelFile.length() &&
            entry.optLong("sizeBytes", -1L) == modelFile.length()
        ) {
            return true
        }
        return backupArtifact(TYPE_LLM, modelFile, sourceUrl)
    }

    fun ensureEmbeddingBackup(
        modelFile: File,
        sourceUrl: String? = RagConfig.EMBEDDING_MODEL_URL
    ): Boolean {
        if (!isValidGguf(modelFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            return false
        }
        val store = resolveWritableStoreDir(create = true) ?: return false
        val backupFile = File(store, modelFile.name)
        val entry = findManifestEntry(store, TYPE_EMBEDDING, modelFile.name)
        if (entry != null &&
            backupFile.exists() &&
            backupFile.length() == modelFile.length() &&
            entry.optLong("sizeBytes", -1L) == modelFile.length()
        ) {
            return true
        }
        return backupArtifact(TYPE_EMBEDDING, modelFile, sourceUrl)
    }

    fun copyLlmToInternalCache(preservedFile: File, internalFile: File): Boolean {
        if (!isValidGguf(preservedFile, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip LLM internal cache copy; invalid source=${preservedFile.absolutePath}")
            return false
        }
        return copyFileAtomic(preservedFile, internalFile)
    }

    fun copyEmbeddingToInternalCache(preservedFile: File, internalFile: File): Boolean {
        if (!isValidGguf(preservedFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip embedding internal cache copy; invalid source=${preservedFile.absolutePath}")
            return false
        }
        return copyFileAtomic(preservedFile, internalFile)
    }

    fun backupLlmModel(modelFile: File, sourceUrl: String? = null): Boolean {
        if (!isValidGguf(modelFile, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip LLM backup; invalid file=${modelFile.absolutePath}")
            return false
        }
        return backupArtifact(TYPE_LLM, modelFile, sourceUrl)
    }

    fun backupEmbeddingModel(modelFile: File, sourceUrl: String? = RagConfig.EMBEDDING_MODEL_URL): Boolean {
        if (!isValidGguf(modelFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            Log.w(TAG, "Skip embedding backup; invalid file=${modelFile.absolutePath}")
            return false
        }
        return backupArtifact(TYPE_EMBEDDING, modelFile, sourceUrl)
    }

    fun restoreLlmModelsInto(internalModelsDir: File): List<File> {
        val store = resolveWritableStoreDir(create = false) ?: return emptyList()
        val entries = readManifest(store).optJSONArray("artifacts") ?: JSONArray()
        val restored = mutableListOf<File>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            if (entry.optString("type") != TYPE_LLM) continue
            val fileName = entry.optString("fileName").takeIf { it.endsWith(".gguf") } ?: continue
            val backupFile = File(store, fileName)
            if (!isBackupEntryValid(entry, backupFile, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
                Log.w(TAG, "Invalid LLM backup entry ignored: $fileName")
                continue
            }
            val target = File(internalModelsDir, fileName)
            if (isValidGguf(target, ModelDownloadManager.LLM_MIN_FILE_SIZE_BYTES)) {
                restored += target
                continue
            }
            if (copyFileAtomic(backupFile, target)) {
                restored += target
                Log.i(TAG, "Restored LLM model from preservation store: ${target.absolutePath}")
            }
        }
        return restored
    }

    fun restoreEmbeddingModelIfMissing(internalEmbeddingFile: File): Boolean {
        if (isValidGguf(internalEmbeddingFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            return true
        }
        val store = resolveWritableStoreDir(create = false) ?: return false
        val entry = findManifestEntry(store, TYPE_EMBEDDING, RagConfig.EMBEDDING_MODEL_FILE)
        val backupFile = File(store, RagConfig.EMBEDDING_MODEL_FILE)
        if (entry == null || !isBackupEntryValid(entry, backupFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES)) {
            return false
        }
        val restored = copyFileAtomic(backupFile, internalEmbeddingFile)
        if (restored) {
            Log.i(TAG, "Restored embedding model from preservation store: ${internalEmbeddingFile.absolutePath}")
        }
        return restored
    }

    fun deleteLlmBackup(fileName: String): Boolean = deleteArtifact(TYPE_LLM, fileName)

    fun deleteEmbeddingBackup(): Boolean = deleteArtifact(TYPE_EMBEDDING, RagConfig.EMBEDDING_MODEL_FILE)

    fun buildStorageStateJson(internalLlmFiles: List<File>, internalEmbeddingFile: File): JSONObject {
        val store = resolveWritableStoreDir(create = false)
        val fallbackRoot = appContext.getExternalFilesDir(null)
        val usingAppSpecificFallback = store != null &&
            fallbackRoot != null &&
            store.absolutePath.startsWith(fallbackRoot.absolutePath)
        val manifest = store?.let { readManifest(it) } ?: JSONObject()
        val artifacts = manifest.optJSONArray("artifacts") ?: JSONArray()
        val llmBackupFiles = mutableListOf<JSONObject>()
        var embeddingBackup: JSONObject? = null

        for (i in 0 until artifacts.length()) {
            val entry = artifacts.optJSONObject(i) ?: continue
            when (entry.optString("type")) {
                TYPE_LLM -> llmBackupFiles += entry
                TYPE_EMBEDDING -> embeddingBackup = entry
            }
        }

        return JSONObject()
            .put(
                "persistentStore",
                JSONObject()
                    .put("available", store != null)
                    .put("path", store?.absolutePath ?: JSONObject.NULL)
                    .put("manifest", store?.let { File(it, MANIFEST_FILE).absolutePath } ?: JSONObject.NULL)
                    .put("sharedStorage", store != null && !usingAppSpecificFallback)
                    .put("survivesUninstall", store != null && !usingAppSpecificFallback)
                    .put("note", "Shared storage is best-effort and depends on Android scoped-storage access.")
            )
            .put(
                "llm",
                JSONObject()
                    .put("internalCount", internalLlmFiles.size)
                    .put("internalBytes", internalLlmFiles.sumOf { it.length().coerceAtLeast(0L) })
                    .put("backupCount", llmBackupFiles.size)
                    .put("backupBytes", llmBackupFiles.sumOf { it.optLong("sizeBytes", 0L) })
                    .put("internalFiles", JSONArray(internalLlmFiles.map { it.name }))
                    .put("backupFiles", JSONArray(llmBackupFiles.map { it.optString("fileName") }))
            )
            .put(
                "embedding",
                JSONObject()
                    .put("internalPresent", isValidGguf(internalEmbeddingFile, RagConfig.EMBEDDING_MIN_FILE_SIZE_BYTES))
                    .put("internalBytes", if (internalEmbeddingFile.exists()) internalEmbeddingFile.length() else 0L)
                    .put("backupPresent", embeddingBackup != null)
                    .put("backupBytes", embeddingBackup?.optLong("sizeBytes", 0L) ?: 0L)
                    .put("fileName", RagConfig.EMBEDDING_MODEL_FILE)
            )
    }

    private fun backupArtifact(type: String, sourceFile: File, sourceUrl: String?): Boolean {
        val store = resolveWritableStoreDir(create = true) ?: return false
        val target = File(store, sourceFile.name)
        if (!copyFileAtomic(sourceFile, target)) return false

        val sha256 = sha256(target)
        val entry = JSONObject()
            .put("type", type)
            .put("fileName", target.name)
            .put("sizeBytes", target.length())
            .put("sha256", sha256)
            .put("sourceUrl", sourceUrl ?: "")
            .put("updatedAtEpochMs", System.currentTimeMillis())

        val manifest = readManifest(store)
        val artifacts = manifest.optJSONArray("artifacts") ?: JSONArray()
        val next = JSONArray()
        for (i in 0 until artifacts.length()) {
            val old = artifacts.optJSONObject(i) ?: continue
            val sameArtifact = old.optString("type") == type && old.optString("fileName") == target.name
            if (!sameArtifact) next.put(old)
        }
        next.put(entry)
        manifest.put("version", 1)
        manifest.put("updatedAtEpochMs", System.currentTimeMillis())
        manifest.put("artifacts", next)
        writeManifest(store, manifest)
        Log.i(TAG, "Backed up $type model to preservation store: ${target.absolutePath}")
        return true
    }

    private fun deleteArtifact(type: String, fileName: String): Boolean {
        val store = resolveWritableStoreDir(create = false) ?: return true
        val file = File(store, fileName)
        val fileDeleted = !file.exists() || file.delete()

        val manifest = readManifest(store)
        val artifacts = manifest.optJSONArray("artifacts") ?: JSONArray()
        val next = JSONArray()
        for (i in 0 until artifacts.length()) {
            val entry = artifacts.optJSONObject(i) ?: continue
            val sameArtifact = entry.optString("type") == type && entry.optString("fileName") == fileName
            if (!sameArtifact) next.put(entry)
        }
        manifest.put("updatedAtEpochMs", System.currentTimeMillis())
        manifest.put("artifacts", next)
        writeManifest(store, manifest)
        return fileDeleted
    }

    private fun resolveWritableStoreDir(create: Boolean): File? {
        val shared = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "$STORE_ROOT/$STORE_MODELS_DIR"
        )
        if (Environment.isExternalStorageManager() && isUsableDir(shared, create)) {
            return shared
        }

        val fallbackRoot = appContext.getExternalFilesDir(null)
        val fallback = fallbackRoot?.let { File(it, "$STORE_ROOT/$STORE_MODELS_DIR") }
        if (fallback != null && isUsableDir(fallback, create)) {
            Log.w(TAG, "Using app-specific fallback preservation store; it will not survive uninstall: ${fallback.absolutePath}")
            return fallback
        }
        return null
    }

    private fun isUsableDir(dir: File, create: Boolean): Boolean {
        return runCatching {
            if (create && !dir.exists() && !dir.mkdirs()) return false
            if (!dir.exists() || !dir.isDirectory) return false
            if (!dir.canRead()) return false
            if (create) {
                val probe = File(dir, ".write_probe")
                FileOutputStream(probe, false).use { it.write(1) }
                probe.delete()
            }
            true
        }.getOrElse { t ->
            Log.w(TAG, "Preservation store unavailable: ${dir.absolutePath} (${t.message})")
            false
        }
    }

    private fun readManifest(store: File): JSONObject {
        val file = File(store, MANIFEST_FILE)
        if (!file.exists()) return JSONObject().put("version", 1).put("artifacts", JSONArray())
        return runCatching { JSONObject(file.readText()) }
            .getOrElse {
                Log.w(TAG, "Failed to parse model preservation manifest; recreating", it)
                JSONObject().put("version", 1).put("artifacts", JSONArray())
            }
    }

    private fun writeManifest(store: File, manifest: JSONObject) {
        val file = File(store, MANIFEST_FILE)
        val tmp = File(store, "$MANIFEST_FILE.tmp")
        tmp.writeText(manifest.toString(2))
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun findManifestEntry(store: File, type: String, fileName: String): JSONObject? {
        val artifacts = readManifest(store).optJSONArray("artifacts") ?: return null
        for (i in 0 until artifacts.length()) {
            val entry = artifacts.optJSONObject(i) ?: continue
            if (entry.optString("type") == type && entry.optString("fileName") == fileName) {
                return entry
            }
        }
        return null
    }

    private fun isBackupEntryValid(entry: JSONObject, file: File, minBytes: Long): Boolean {
        if (!isValidGguf(file, minBytes)) return false
        val expectedSize = entry.optLong("sizeBytes", -1L)
        if (expectedSize > 0 && expectedSize != file.length()) return false
        val expectedHash = entry.optString("sha256").takeIf { it.isNotBlank() }
        return expectedHash == null || expectedHash.equals(sha256(file), ignoreCase = true)
    }

    private fun copyFileAtomic(source: File, target: File): Boolean {
        return runCatching {
            if (source.absolutePath == target.absolutePath) return true
            target.parentFile?.mkdirs()
            if (target.exists() && target.length() == source.length() && isGgufHeader(target)) return true
            val tmp = File(target.parentFile, "${target.name}.tmp.${System.currentTimeMillis()}")
            FileInputStream(source).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrElse { t ->
            Log.e(TAG, "Failed to copy model artifact ${source.absolutePath} -> ${target.absolutePath}", t)
            false
        }
    }

    private fun isValidGguf(file: File, minBytes: Long): Boolean =
        file.exists() && file.length() >= minBytes && isGgufHeader(file)

    private fun isGgufHeader(file: File): Boolean {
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
}

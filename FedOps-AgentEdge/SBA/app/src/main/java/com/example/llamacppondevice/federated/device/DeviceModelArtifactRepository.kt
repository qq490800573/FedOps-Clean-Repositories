package com.example.llamacppondevice.federated.device

import android.content.Context
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import com.example.llamacppondevice.federated.web.FedOpsWebConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Registry version identity must be taken from the server's `id` field. */
data class RemoteModelVersion(
    val id: String,
    val version: String,
    val role: String,
    val format: String,
    val source: String,
    val fileName: String,
    val checksum: String,
    val size: Long?,
    val createdAt: String
)

data class ModelHistory(
    val taskId: String,
    val canDownloadModels: Boolean,
    val models: List<RemoteModelVersion>
)

data class CachedModelArtifact(
    val file: File,
    val modelVersionId: String,
    val sha256: String,
    val bytes: Long
)

/**
 * Registry metadata, download URL and binary artifact are all obtained using
 * the existing FedOps authenticated API. No direct MongoDB or MinIO access.
 * Cached .pth files are not directly executable by ONNX Runtime.
 */
class DeviceModelArtifactRepository(
    context: Context,
    private val client: FedOpsWebApiClient = FedOpsWebClientProvider.apiClient
) {
    private val root = File(context.applicationContext.filesDir, "fedops/model-artifacts")

    suspend fun listModels(taskTitle: String): ModelHistory {
        require(SAFE_TITLE.matches(taskTitle))
        val result = client.get(FedOpsWebConfig.apiPath("/model/$taskTitle/hub"))
        if (!result.isSuccessful) throw IOException("Model Hub HTTP ${result.code}")
        val json = JSONObject(result.body)
        val taskId = json.optJSONObject("task")?.optString("taskId").orEmpty()
        val permission = json.optJSONObject("permissions")?.optBoolean("canDownloadModels", false) ?: false
        val raw = json.optJSONArray("models")
        val versions = buildList {
            if (raw != null) for (i in 0 until raw.length()) {
                val m = raw.optJSONObject(i) ?: continue
                val id = m.optString("id")
                if (!OBJECT_ID.matches(id)) continue
                add(RemoteModelVersion(
                    id = id,
                    version = m.optString("version", "?"),
                    role = m.optString("role", "unknown"),
                    format = m.optString("format", "unknown"),
                    source = m.optString("source", "unknown"),
                    fileName = m.optString("name", ""),
                    checksum = if (m.isNull("checksum")) "" else m.getString("checksum").lowercase(),
                    size = if (m.has("size") && !m.isNull("size")) m.optLong("size").takeIf { it > 0 } else null,
                    createdAt = m.optString("createdAt", "")
                ))
            }
        }
        return ModelHistory(taskId, permission, versions.distinctBy { it.id })
    }

    suspend fun download(
        taskId: String,
        taskTitle: String,
        model: RemoteModelVersion,
        onProgress: (Long, Long?) -> Unit = { _, _ -> }
    ): CachedModelArtifact = withContext(Dispatchers.IO) {
        require(OBJECT_ID.matches(taskId)) { "Invalid task ID" }
        require(OBJECT_ID.matches(model.id)) { "Invalid model version ID" }
        require(SAFE_TITLE.matches(taskTitle))
        val ext = when (model.format.lowercase()) {
            "pth" -> "pth"
            "safetensors" -> "safetensors"
            "onnx" -> "onnx"
            else -> throw IllegalArgumentException("Unsupported artifact format: ${model.format}")
        }
        val endpoint = FedOpsWebConfig.apiPath("/model/$taskTitle/versions/${model.id}/download")
        val response = client.get("$endpoint?transport=authenticated&integrity=sha256")
        if (!response.isSuccessful) throw IOException("Download authorization HTTP ${response.code}")
        val url = JSONObject(response.body).getString("url")
        val registryPath = "/fedops/api/task-releases/tasks/$taskId/models/${model.id}/artifact"
        require(url == registryPath || url == "/fedops/api/model/$taskTitle/versions/${model.id}/download") { "Unexpected registry URL" }
        val size = requireNotNull(model.size) { "Missing registry size" }
        val integrity = JSONObject(response.body).optJSONObject("integrity")
        if (integrity != null) require(integrity.getString("taskId") == taskId &&
            integrity.getString("modelVersionId") == model.id && integrity.getLong("size") == size)
        val checksum = integrity?.getString("checksum") ?: model.checksum
        require(SHA256.matches(checksum) && (model.checksum.isBlank() || model.checksum == checksum)) { "Unverified registry digest" }
        val directory = File(root, "$taskId/${model.id}/${checksum}")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create cache directory")
        val finalFile = File(directory, "model.$ext")
        if (finalFile.isFile && finalFile.length() == size && digest(finalFile) == checksum) {
            return@withContext CachedModelArtifact(finalFile, model.id, checksum, size)
        }
        val temp = File.createTempFile("model-", ".part", directory)
        try {
            val bytes = client.downloadRegistryArtifact(url, temp, onProgress = onProgress,
                expectedSize = size, expectedSha256 = checksum)
            if (bytes != size) {
                throw IOException("Artifact size mismatch: $bytes vs ${model.size}")
            }
            val actualHash = digest(temp)
            if (actualHash != checksum) throw IOException("Artifact SHA-256 mismatch")
            // Rename inside a single directory; do not expose an unverified partial file.
            if (!temp.renameTo(finalFile)) throw IOException("Cannot finalize artifact")
            File(directory, "metadata.json").writeText(JSONObject()
                .put("taskId", taskId)
                .put("taskTitle", taskTitle)
                .put("modelVersionId", model.id)
                .put("versionLabel", model.version)
                .put("format", model.format)
                .put("checksum", actualHash)
                .put("size", bytes)
                .put("downloadedAt", System.currentTimeMillis())
                .toString(2))
            CachedModelArtifact(finalFile, model.id, actualHash, bytes)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n == -1) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private companion object {
        val OBJECT_ID = Regex("[0-9a-fA-F]{24}")
        val SHA256 = Regex("[0-9a-f]{64}")
        val SAFE_TITLE = Regex("[A-Za-z0-9_-]+")
    }
}

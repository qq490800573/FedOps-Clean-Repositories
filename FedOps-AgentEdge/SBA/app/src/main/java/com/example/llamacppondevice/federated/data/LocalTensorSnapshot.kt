package com.example.llamacppondevice.federated.data

import android.content.Context
import android.net.Uri
import com.example.llamacppondevice.engine.GenericTensorDataProvider
import com.example.llamacppondevice.engine.JsonTensorDataProvider
import com.example.llamacppondevice.engine.SourceRawDataConsumer
import com.example.llamacppondevice.engine.readGenericTensorJson
import com.example.llamacppondevice.engine.tensorContractDigest
import com.fedops.data.FileTensorSource
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

internal data class OpenedLocalTensor(val provider: GenericTensorDataProvider, val sha256: String)

internal object LocalTensorSnapshot {
    private val snapshotName = Regex("(health|local)-[a-f0-9]{64}\\.json|local-[a-f0-9]{64}\\.idx\\.zip")

    fun openFile(file: File, declaration: JSONObject): GenericTensorDataProvider =
        if (file.name.endsWith(".idx.zip")) {
            SourceRawDataConsumer.compact(file, declaration.toString())
        } else {
            JsonTensorDataProvider(file.inputStream().use(::readGenericTensorJson), declaration)
        }

    fun open(context: Context, uri: String, declaration: JSONObject, manifestSha: String): OpenedLocalTensor {
        val parsed = Uri.parse(uri)
        require(parsed.scheme == "file" && parsed.authority.isNullOrEmpty()) { "SNAPSHOT_SCOPE_MISMATCH" }
        return openBound(File(context.filesDir, "fedops/local-data"), File(requireNotNull(parsed.path)), declaration, manifestSha)
    }

    fun openBound(root: File, requestedFile: File, declaration: JSONObject, manifestSha: String): OpenedLocalTensor {
        val scope = LocalSourceRegistry.partition(manifestSha)
        val partition = File(root.canonicalFile, scope)
        val file = File(partition, requestedFile.name)
        val requestedParent = requestedFile.absoluteFile.parentFile
        // Android can expose the same private directory under different mount paths.
        // Compare directory identity while rejecting links at the partition and payload.
        require(requestedParent?.name == scope &&
            !Files.isSymbolicLink(requestedParent.toPath()) &&
            !Files.isSymbolicLink(requestedFile.toPath()) &&
            !Files.isSymbolicLink(partition.toPath()) &&
            !Files.isSymbolicLink(file.toPath()) &&
            runCatching { Files.isSameFile(requestedParent.toPath(), partition.toPath()) }.getOrDefault(false)) {
            "SNAPSHOT_SCOPE_MISMATCH"
        }
        require(snapshotName.matches(file.name)) { "SNAPSHOT_ID_INVALID" }
        val compact = file.name.endsWith(".idx.zip")
        val id = file.name.removeSuffix(if (compact) ".idx.zip" else ".json")
        val metadata = File(partition, "dataset-$id.json")
        require(metadata == metadata.canonicalFile && metadata.isFile) { "SNAPSHOT_DESCRIPTOR_INVALID" }
        val descriptor = JSONObject(metadata.readText())
        val origin = if (id.startsWith("health-")) "healthcollector" else "local"
        require(descriptor.getString("datasetId") == id &&
            descriptor.getString("payloadFile") == file.name &&
            descriptor.getString("origin") == origin &&
            descriptor.getString("conversionContractSha256") == tensorContractDigest(declaration)) {
            "SNAPSHOT_BINDING_MISMATCH"
        }
        val expected = descriptor.getString("payloadSha256")
        if (compact) {
            require(id == "local-$expected" && FileTensorSource.fileSha(file) == expected) { "SNAPSHOT_INTEGRITY_MISMATCH" }
            val provider = openFile(file, declaration)
            require(FileTensorSource.fileSha(file) == expected) { "SNAPSHOT_CHANGED" }
            return OpenedLocalTensor(provider, expected)
        }

        val raw = file.inputStream().use(::readGenericTensorJson)
        require(FileTensorSource.sha(raw.toByteArray(Charsets.UTF_8)) == expected) { "SNAPSHOT_INTEGRITY_MISMATCH" }
        JSONObject(raw).optJSONObject("rawSourceEvidence")?.let { evidence ->
            require(id.substringAfter('-') == evidence.getString("sourceFileSha256")) { "SNAPSHOT_DATASET_MISMATCH" }
        }
        return OpenedLocalTensor(JsonTensorDataProvider(raw, declaration), expected)
    }
}

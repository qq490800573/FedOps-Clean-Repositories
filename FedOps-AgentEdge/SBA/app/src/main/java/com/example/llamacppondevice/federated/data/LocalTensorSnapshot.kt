package com.example.llamacppondevice.federated.data

import android.content.Context
import android.net.Uri
import com.example.llamacppondevice.engine.*
import com.fedops.data.FileTensorSource
import org.json.JSONObject
import java.io.File

internal data class OpenedLocalTensor(val provider: GenericTensorDataProvider,val sha256: String)
internal object LocalTensorSnapshot {
    fun openFile(file: File, declaration: JSONObject): GenericTensorDataProvider = if(file.name.endsWith(".idx.zip"))
        SourceRawDataConsumer.compact(file,declaration.toString()) else JsonTensorDataProvider(file.readText(),declaration)
    fun open(context: Context, uri: String, declaration: JSONObject, manifestSha: String): OpenedLocalTensor {
        val parsed=Uri.parse(uri)
        if(parsed.scheme=="file" && parsed.path?.endsWith(".idx.zip")==true) {
            val file=File(requireNotNull(parsed.path)).canonicalFile
            val root=File(context.filesDir,"fedops/local-data").canonicalFile
            require(file.parentFile?.parentFile==root && file.parentFile?.name==LocalSourceRegistry.partition(manifestSha)) { "COMPACT_SNAPSHOT_SCOPE" }
            val id=file.name.removeSuffix(".idx.zip")
            require(id.matches(Regex("local-[a-f0-9]{64}"))) { "COMPACT_SNAPSHOT_ID" }
            val metaFile=File(file.parentFile,"dataset-$id.json");require(metaFile.canonicalFile.parentFile==file.parentFile)
            val meta=JSONObject(metaFile.readText());val sha=FileTensorSource.fileSha(file)
            require(meta.getString("datasetId")==id && meta.getString("payloadFile")==file.name && meta.getString("payloadSha256")==sha && id=="local-$sha" && meta.getString("conversionContractSha256")==tensorContractDigest(declaration)) { "COMPACT_SNAPSHOT_BINDING" }
            val provider=openFile(file,declaration)
            require(FileTensorSource.fileSha(file)==sha) { "COMPACT_SNAPSHOT_CHANGED" }
            return OpenedLocalTensor(provider,sha)
        }
        val raw=context.contentResolver.openInputStream(parsed)?.use { readGenericTensorJson(it) } ?: error("LOCAL_DATA_UNAVAILABLE")
        return OpenedLocalTensor(JsonTensorDataProvider(raw,declaration),FileTensorSource.sha(raw.toByteArray(Charsets.UTF_8)))
    }
}

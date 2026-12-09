package com.example.llamacppondevice.federated.device

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Exact v2 download-only installation, no Runtime pointer and no FL activation. */
object SourceDeliveryInstaller {
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun directory(root:File,manifest:JsonObject,scope:SourceDeliveryScope):File {
        val partition=sha("${scope.serverId}:${scope.recipientAccountId}:${scope.taskId}".toByteArray(Charsets.UTF_8))
        val identity=sha((manifest.get("releaseId").asString+":"+manifest.get("artifactSetManifestSha256").asString+(if(manifest.has("requestId")) ":"+manifest.get("manifestSha256").asString else "")).toByteArray(Charsets.UTF_8))
        return File(File(root,partition),identity)
    }
    fun installed(root:File,manifest:JsonObject,scope:SourceDeliveryScope):File? {
        SourceDeliveryManifest.validate(manifest,scope)
        val version=directory(root,manifest,scope)
        if(!version.exists())return null
        check(JsonParser.parseString(File(version,"installed-manifest.json").readText()).asJsonObject.get("manifestSha256")==manifest.get("manifestSha256"))
        verify(version,manifest);return version
    }
    fun verify(root:File,manifest:JsonObject) {
        for(entry in manifest.getAsJsonArray("downloads")) {
            val descriptor=entry.asJsonObject;val file=File(root,descriptor.get("path").asString)
            check(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
            check(file.isFile && file.length()==descriptor.get("size").asLong){"Installed artifact size mismatch"}
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
            check(digest.digest().joinToString(""){"%02x".format(it)}==descriptor.get("sha256").asString){"Installed artifact SHA mismatch"}
        }
    }
    suspend fun install(root:File,manifest:JsonObject,scope:SourceDeliveryScope,checkSession:()->Unit,
        reauthorize:suspend()->Unit,download:suspend(JsonObject,File)->Unit):File {
        SourceDeliveryManifest.validate(manifest,scope);checkSession();reauthorize();checkSession()
        installed(root,manifest,scope)?.let{reauthorize();checkSession();return it}
        val version=directory(root,manifest,scope);val parent=version.parentFile!!;check(parent.isDirectory||parent.mkdirs())
        val staging=File(parent,".staging-${UUID.randomUUID()}");check(staging.mkdir())
        try {
            for(entry in manifest.getAsJsonArray("downloads")) {
                checkSession();val descriptor=entry.asJsonObject
                val file=File(staging,descriptor.get("path").asString);file.parentFile?.mkdirs();download(descriptor,file);checkSession()
            }
            verify(staging,manifest);File(staging,"installed-manifest.json").writeText(manifest.toString())
            reauthorize();checkSession()
            if(version.exists())checkNotNull(installed(root,manifest,scope)) else check(staging.renameTo(version)){"Atomic installation failed"}
            return version
        } finally {staging.deleteRecursively()}
    }
}

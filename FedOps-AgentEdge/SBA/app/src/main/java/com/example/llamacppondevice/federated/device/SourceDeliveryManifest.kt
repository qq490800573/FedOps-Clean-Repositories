package com.example.llamacppondevice.federated.device

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.security.MessageDigest

data class SourceDeliveryScope(val serverId: String, val recipientAccountId: String, val taskId: String) {
    var deviceId: String? = null
        private set
    constructor(serverId:String, recipientAccountId:String, taskId:String, deviceId:String?):this(serverId,recipientAccountId,taskId){this.deviceId=deviceId}
}

/** V2 installation contract. Installation is deliberately separate from Device execution activation. */
object SourceDeliveryManifest {
    private val shaPattern=Regex("[a-f0-9]{64}")
    fun canonical(value: JsonElement): String = when {
        value.isJsonObject -> value.asJsonObject.entrySet().sortedBy { it.key }.joinToString(",","{","}") { (k,v) -> com.google.gson.JsonPrimitive(k).toString()+":"+canonical(v) }
        value.isJsonArray -> value.asJsonArray.joinToString(",","[","]") { canonical(it) }
        else -> value.toString()
    }
    private fun sha(value: JsonElement)=MessageDigest.getInstance("SHA-256").digest(canonical(value).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun validate(manifest: JsonObject, scope: SourceDeliveryScope) = validateIdentity(manifest,scope,true)
    /** Installed bytes can be inspected after download expiry. This never authorizes download/execution. */
    fun validateInstalled(manifest:JsonObject,scope:SourceDeliveryScope) = validateIdentity(manifest,scope,false)
    private fun validateIdentity(manifest: JsonObject, scope: SourceDeliveryScope, requireLiveDownload:Boolean) {
        require(manifest.get("schemaVersion").asString=="2.0.0" && manifest.get("available").asBoolean)
        require(manifest.get("serverId").asString==scope.serverId && manifest.get("recipientAccountId").asString==scope.recipientAccountId && manifest.get("taskId").asString==scope.taskId) { "Delivery session scope mismatch" }
        require(manifest.get("deviceCertification").asString=="not-certified" && !manifest.get("executionAuthorized").asBoolean) { "Unsupported execution authorization contract" }
        val bundle=manifest.getAsJsonObject("deviceBundle")
        require(bundle.get("schemaVersion").asString=="1.2.0" && bundle.get("targetPlatform").asString=="android")
        for(key in listOf("artifactSetId","taskId","modelVersionId","targetPlatform"))require(bundle.get(key)==manifest.get(key))
        require(sha(bundle)==manifest.get("artifactSetManifestSha256").asString) { "Artifact Manifest SHA mismatch" }
        val provenance=bundle.getAsJsonObject("provenance");val source=provenance.getAsJsonObject("source")
        require(provenance.get("identityKind").asString=="release-snapshot-v2")
        require(provenance.get("snapshotDigest")==manifest.get("snapshotDigest") && source.get("sourceIdentityDigest")==manifest.get("sourceIdentityDigest"))
        require(source.get("taskId")==manifest.get("taskId"))
        val extended=manifest.has("sourceReleaseId") || manifest.has("sourceRevision")
        if(extended){
            require(manifest.has("sourceReleaseId") && manifest.has("sourceRevision"))
            require(source.get("releaseId")==manifest.get("sourceReleaseId") && source.get("revision")==manifest.get("sourceRevision"))
            require(manifest.get("sourceReleaseId").asString!=manifest.get("releaseId").asString && manifest.get("sourceRevision").asInt>0 && manifest.get("sourceRevision").asInt<manifest.get("revision").asInt)
        }else for(key in listOf("releaseId","revision"))require(source.get(key)==manifest.get(key))
        validateSourceAuthority(manifest,source,provenance)
        require(source.get("accountKey")==manifest.get("sourceAccountKey"))
        val identity=source.deepCopy();identity.remove("sourceIdentityDigest");identity.remove("verifiedAt");identity.remove("releaseStatusAtVerification")
        require(sha(identity)==source.get("sourceIdentityDigest").asString)
        val profile=manifest.getAsJsonObject("runtimeProfile");val runtime=bundle.getAsJsonObject("runtime")
        require(profile.get("id")==runtime.get("id") && profile.get("version")==runtime.get("version") && runtime.get("versionRange").asString=="="+profile.get("version").asString)
        require(source.get("modelVersionId")==manifest.get("modelVersionId") && source.get("checkpointSha256")==bundle.get("modelSha256"))
        require(source.get("parameterSignatureFingerprint")==bundle.getAsJsonObject("modelContract").get("parameterSignatureFingerprint"))
        require(runtime.get("id")==manifest.get("runtimeProviderId"))
        require(bundle.getAsJsonObject("publicationPolicy").get("deviceCertification").asString=="not-certified")
        val binding=JsonObject();for(key in listOf("artifactSetId","artifactSetManifestSha256","releaseId","snapshotDigest","sourceIdentityDigest","runtimeProfile","serverId","taskId","sourceAccountKey","revision"))binding.add(key,manifest.get(key))
        if(extended) for(key in listOf("sourceReleaseId","sourceRevision")) binding.add(key,manifest.get(key))
        if (manifest.has("requestId")) {
            require(scope.deviceId != null && manifest.get("deviceId").asString == scope.deviceId) { "Device download grant mismatch" }
            require(manifest.get("requestId").asString.matches(Regex("download-[a-f0-9]{64}")))
            require(manifest.get("requestAttempt").asInt > 0)
            val expiry=java.time.Instant.parse(manifest.get("grantExpiresAt").asString)
            if(requireLiveDownload)require(expiry.isAfter(java.time.Instant.now())) { "Download grant expired" }
            for (key in listOf("requestId","requestAttempt","recipientAccountId","deviceId","grantExpiresAt","runtimeCompatibility")) binding.add(key,manifest.get(key))
        }

        require(sha(binding)==manifest.get("bindingSha256").asString && manifest.get("deliveryReleaseId").asString=="device-"+sha(binding))
        val digest=manifest.get("manifestSha256").asString;require(shaPattern.matches(digest))
        val unsigned=manifest.deepCopy();unsigned.remove("manifestSha256")
        val downloads=manifest.getAsJsonArray("downloads");val declared=bundle.getAsJsonArray("files").map { it.asJsonObject }.associateBy { it.get("path").asString }
        require(downloads.size()==declared.size && declared.size==bundle.getAsJsonArray("files").size())
        val paths=mutableSetOf<String>()
        for((index,entry) in downloads.withIndex()) {
            val file=entry.asJsonObject;val path=file.get("path").asString
            require(paths.add(path) && path.matches(Regex("[A-Za-z0-9._/-]+")) && !path.startsWith('/') && path.split('/').none { it in listOf("",".","..") } && path!="installed-manifest.json")
            val original=checkNotNull(declared[path]);for(key in listOf("size","sha256","role"))require(original.get(key)==file.get(key))
            require(file.get("size").asLong>=0 && shaPattern.matches(file.get("sha256").asString))
            val fileId=androidFreeBase64(path.toByteArray(Charsets.UTF_8));require(file.get("fileId").asString==fileId)
            val url="/fedops/api/task-releases/tasks/${scope.taskId}/device-delivery/v2/releases/${manifest.get("deliveryReleaseId").asString}/files/$fileId"
            require(file.get("url").asString==url) { "Owner or untrusted download URL rejected" }
            unsigned.getAsJsonArray("downloads")[index].asJsonObject.addProperty("url",url)
        }
        require(sha(unsigned)==digest) { "Account-bound Delivery Manifest SHA mismatch" }
    }
    // Structural validation is also used for installed bytes. Download authority is
    // established by authenticated manifest reads and server rechecks, not this JSON.
    private fun validateSourceAuthority(manifest:JsonObject, source:JsonObject, provenance:JsonObject) {
        if(source.get("serverId")==manifest.get("serverId")) {
            require(!manifest.has("sourceAuthorityBinding")) { "Unexpected Source Authority binding" }
            return
        }
        val proof=manifest.getAsJsonObject("sourceAuthorityBinding")
        require(proof!=null && manifest.has("requestId")) { "Cross-Authority delivery proof required" }
        require(proof.get("schemaVersion")?.asString=="1.0.0" &&
            proof.get("trust")?.asString=="authenticated-delivery-readback") { "Unsupported Source Authority proof" }
        val expected=mapOf("deliveryServerId" to manifest.get("serverId"),
            "sourceServerId" to source.get("serverId"),"conversionRunId" to provenance.get("conversionRunId")) +
            listOf("deliveryReleaseId","recipientAccountId","deviceId","taskId","releaseId","revision",
                "sourceIdentityDigest","snapshotDigest","artifactSetId","artifactSetManifestSha256",
                "requestId","requestAttempt","grantExpiresAt").associateWith { manifest.get(it) }
        require(proof.keySet()==expected.keys+setOf("schemaVersion","trust") &&
            expected.all { (key,value)->value!=null && !value.isJsonNull && proof.get(key)==value }) {
            "Source Authority proof binding mismatch"
        }
    }

    fun validateRuntime(manifest: JsonObject, applicationAbi: String, ortVersion: String) {
        if (!manifest.has("requestId")) return
        val compatibility=manifest.getAsJsonObject("runtimeCompatibility")
        fun version(v:String):List<Int> { require(v.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")));return v.split('.').map{it.toInt()} }
        val actual=version(applicationAbi);val minimum=version(compatibility.get("minimumApplicationAbi").asString)
        val first=actual.zip(minimum).firstOrNull{it.first!=it.second}
        require(first==null || first.first>first.second) { "Android application ABI is incompatible" }
        require(compatibility.get("ortVersion").asString==ortVersion) { "ORT library is incompatible" }
        require(!compatibility.get("deviceCertified").asBoolean) { "Download cannot certify execution" }
    }
    private fun androidFreeBase64(bytes: ByteArray)=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

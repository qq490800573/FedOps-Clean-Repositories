package com.example.llamacppondevice.federated.device

import android.content.Context
import android.util.AtomicFile
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Published delivery uses the account session; an installed bundle is not training eligibility. */
class PublishedDeviceReleaseRepository(
    private val context: Context,
    private val api: FedOpsWebApiClient = FedOpsWebClientProvider.apiClient,
    installationScope: String? = null,
    private val currentSourceScope: () -> SourceDeliveryScope? = { null },
    private val onSourceAuthority: (String) -> Unit = {}
) {
    init { require(installationScope == null || installationScope.matches(Regex("[a-f0-9]{64}"))) }
    private val root = File(context.filesDir, "fedops/published-device-releases" + (installationScope?.let { "/sessions/$it" } ?: ""))
    private val sessionMarker = api.sessionMarker()
    private fun requireScope(scope: SourceDeliveryScope) {
        api.requireSession(sessionMarker)
        check(api.hasSessionCookies() && currentSourceScope()==scope && (currentSourceScope()?.deviceId == null || currentSourceScope()?.deviceId==scope.deviceId)) { "Current authenticated session scope changed" }
    }
    suspend fun discoverCurrentSourceBound(taskId: String, accountId: String): JsonObject {
        api.requireSession(sessionMarker)
        require(taskId.matches(Regex("[a-fA-F0-9]{24}")))
        val response=api.get("/fedops/api/task-releases/tasks/$taskId/device-delivery/v2/releases")
        if(!response.isSuccessful) throw com.example.llamacppondevice.federated.web.FedOpsApiException(response.code,"Source Delivery discovery HTTP ${response.code}")
        api.requireSession(sessionMarker)
        var listing=JsonParser.parseString(response.body).asJsonObject
        check(listing.get("taskId").asString==taskId && listing.get("recipientAccountId").asString==accountId)
        onSourceAuthority(listing.get("serverId").asString)
        val installation = withContext(Dispatchers.IO) { com.example.llamacppondevice.federated.device.status.DeviceInstallationIdentity(File(context.noBackupFilesDir,"fedops-device")).getOrCreate() }
        val registration=com.example.llamacppondevice.federated.device.status.DevicePresenceClient(context,api).lookup(taskId,accountId,listing.get("serverId").asString)
        val deviceId = registration?.get("deviceId")?.asString ?: com.example.llamacppondevice.federated.device.status.DeviceInstallationIdentity.forAuthority(listing,taskId,accountId,installation)
        val scopedResponse = api.get("/fedops/api/task-releases/tasks/$taskId/device-delivery/v2/releases",mapOf("X-FedOps-Device-ID" to deviceId))
        check(scopedResponse.isSuccessful) { "Device delivery lookup failed" }; api.requireSession(sessionMarker)
        listing=JsonParser.parseString(scopedResponse.body).asJsonObject
        check(listing.get("taskId").asString==taskId && listing.get("recipientAccountId").asString==accountId)
        val scope=SourceDeliveryScope(listing.get("serverId").asString,accountId,taskId,deviceId)
        requireScope(scope)
        // Backend only lists current Published authorized bindings. Never choose a revision/latest heuristic.
        val items=listing.getAsJsonArray("items")
        check(items.size()==1) { if(items.size()==0) "No authorized v2 delivery for the current Published Release" else "Multiple authorized artifacts: select an exact delivery before download" }
        return discoverSourceBound(scope,items.single().asJsonObject.get("deliveryReleaseId").asString)
    }

    suspend fun discover(taskId: String): JsonObject {
        api.requireSession(sessionMarker)
        require(taskId.matches(Regex("[a-fA-F0-9]{24}"))) { "Invalid registry Task ID" }
        val response = api.get("/fedops/api/task-releases/tasks/$taskId/device-artifacts?platform=android")
        check(response.isSuccessful) { "Device Manifest HTTP ${response.code}" }
        api.requireSession(sessionMarker)
        return JsonParser.parseString(response.body).asJsonObject.also { validate(it, taskId) }
    }

    suspend fun listSourceBound(scope: SourceDeliveryScope): JsonObject {
        requireScope(scope)
        require(scope.taskId.matches(Regex("[a-fA-F0-9]{24}")))
        val response=api.get("/fedops/api/task-releases/tasks/${scope.taskId}/device-delivery/v2/releases")
        check(response.isSuccessful) { "Source Delivery discovery HTTP ${response.code}" }
        requireScope(scope)
        return JsonParser.parseString(response.body).asJsonObject.also {
            check(it.get("serverId").asString==scope.serverId && it.get("recipientAccountId").asString==scope.recipientAccountId && it.get("taskId").asString==scope.taskId)
            // Records are only lookup hints; discoverSourceBound revalidates the full exact Manifest.
        }
    }

    suspend fun discoverSourceBound(scope: SourceDeliveryScope, deliveryReleaseId: String): JsonObject {
        requireScope(scope)
        require(scope.taskId.matches(Regex("[a-fA-F0-9]{24}")) && deliveryReleaseId.matches(Regex("device-[a-f0-9]{64}")))
        val response=api.get("/fedops/api/task-releases/tasks/${scope.taskId}/device-delivery/v2/releases/$deliveryReleaseId/manifest",scope.deviceId?.let {mapOf("X-FedOps-Device-ID" to it)} ?: emptyMap())
        if(!response.isSuccessful) throw com.example.llamacppondevice.federated.web.FedOpsApiException(response.code,"Source Delivery HTTP ${response.code}")
        requireScope(scope)
        return JsonParser.parseString(response.body).asJsonObject.also {
            SourceDeliveryManifest.validate(it,scope)
            check(it.get("deliveryReleaseId").asString==deliveryReleaseId) { "Delivery grant readback mismatch" }
        }
    }

    /** Capabilities must come from a locally registered provider, never copied from the bundle. */
    suspend fun resolve(taskId: String, capabilities: JsonObject): JsonObject {
        api.requireSession(sessionMarker)
        require(taskId.matches(Regex("[a-fA-F0-9]{24}")))
        val response = api.postJson("/fedops/api/task-releases/tasks/$taskId/device-artifacts/resolve", capabilities.toString())
        check(response.isSuccessful) { "Capability Resolution HTTP ${response.code}" }
        api.requireSession(sessionMarker)
        return JsonParser.parseString(response.body).asJsonObject.also { validate(it, taskId) }
    }

    /** Every file is staged and verified before the single active pointer changes. Old versions survive failures. */
    suspend fun install(manifest: JsonObject, taskId: String, sourceScope: SourceDeliveryScope? = null): File = install(manifest,taskId,sourceScope){_,_,_->}
    suspend fun install(manifest: JsonObject, taskId: String, sourceScope: SourceDeliveryScope? = null, onStage: (String,Int,Int)->Unit): File = lock.withLock {
        withContext(Dispatchers.IO) {
            api.requireSession(sessionMarker)
            if(manifest.get("schemaVersion")?.asString=="2.0.0") {
                val scope=checkNotNull(sourceScope)
                if(manifest.has("requestId")) SourceDeliveryManifest.validateRuntime(manifest,com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI,ai.onnxruntime.OrtEnvironment.getEnvironment().version)
                var completed = 0
                val count = manifest.getAsJsonArray("downloads").size()
                return@withContext SourceDeliveryInstaller.install(root,manifest,scope,{requireScope(scope)},
                    {val fresh=discoverSourceBound(scope,manifest.get("deliveryReleaseId").asString);check(fresh.get("manifestSha256")==manifest.get("manifestSha256")){"Source authorization changed"}},
                    {file,target->onStage("DOWNLOADING",completed,count);api.downloadDeviceArtifact(file.get("url").asString,target,file.get("size").asLong,file.get("sha256").asString,manifest.get("manifestSha256").asString,scope.deviceId);completed++;if(completed==count)onStage("VERIFYING",completed,count)})
            }
            validate(manifest, taskId)
            val taskRoot = File(root, taskId).apply { mkdirs() }
            val identity = sha((manifest.get("releaseId").asString + ":" + manifest.get("artifactSetManifestSha256").asString).toByteArray(Charsets.UTF_8))
            val version = File(taskRoot, identity)
            if (version.exists()) {
                verifyFiles(version, manifest)
                api.requireSession(sessionMarker)
                activate(taskRoot, identity)
                return@withContext version
            }
            val staging = File(taskRoot, ".staging-${UUID.randomUUID()}").apply { mkdirs() }
            try {
                for (entry in manifest.getAsJsonArray("downloads")) {
                    val file = entry.asJsonObject
                    api.downloadDeviceArtifact(file.get("url").asString, File(staging, file.get("path").asString),
                        file.get("size").asLong, file.get("sha256").asString)
                }
                api.requireSession(sessionMarker)
                File(staging, "installed-manifest.json").writeText(manifest.toString())
                // Never overwrite an existing installation; verify it before reuse.
                if (version.exists()) {
                    verifyFiles(version, manifest)
                } else {
                    check(staging.renameTo(version)) { "Cannot commit staged installation" }
                }
                api.requireSession(sessionMarker)
                activate(taskRoot, identity)
                version
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    fun installedSourceBound(manifest: JsonObject, scope: SourceDeliveryScope): File? {
        requireScope(scope);return SourceDeliveryInstaller.installed(root,manifest,scope)
    }

    private fun activate(taskRoot: File, identity: String) = synchronized(pointerLock) {
        val pointer = AtomicFile(File(taskRoot, "active"))
        val output = pointer.startWrite()
        try {
            output.write(identity.toByteArray(Charsets.US_ASCII))
            pointer.finishWrite(output)
        } catch (error: Throwable) {
            pointer.failWrite(output)
            throw error
        }
    }

    fun active(taskId: String): File? = synchronized(pointerLock) {
        require(taskId.matches(Regex("[a-fA-F0-9]{24}")))
        val taskRoot = File(root, taskId)
        val pointer = AtomicFile(File(taskRoot, "active"))
        if (!pointer.baseFile.exists() && !File(taskRoot, "active.bak").exists()) return@synchronized null
        val identity = pointer.openRead().use { it.readBytes().toString(Charsets.US_ASCII) }
        check(identity.matches(Regex("[a-f0-9]{64}"))) { "Invalid installed pointer" }
        val version = File(taskRoot, identity)
        val manifest = JsonParser.parseString(File(version, "installed-manifest.json").readText()).asJsonObject
        validate(manifest, taskId)
        verifyFiles(version, manifest)
        version
    }

    companion object {
        private val lock = Mutex()
        private val pointerLock = Any()
        private val digestPattern = Regex("[a-f0-9]{64}")
        private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun validate(manifest: JsonObject, taskId: String) {
            check(manifest.get("schemaVersion")?.asString != "2.0.0") { "Source delivery requires v2 validation" }
            check(manifest.get("available")?.asBoolean == true) { "No Published Android ArtifactSet" }
            check(manifest.get("artifactSetId").asString.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid ArtifactSet ID" }
            check(manifest.get("releaseId").asString.matches(Regex("[A-Za-z0-9_-]{1,256}")))
            check(digestPattern.matches(manifest.get("artifactSetManifestSha256").asString))
            val bundle = manifest.getAsJsonObject("deviceBundle")
            check(bundle.get("taskId").asString == taskId && bundle.get("targetPlatform").asString == "android") { "Task/platform mismatch" }
            for (key in listOf("artifactSetId", "modelVersionId", "targetPlatform")) {
                check(bundle.get(key) == manifest.get(key)) { "Bundle identity mismatch: $key" }
            }
            check(bundle.getAsJsonObject("runtime").get("id").asString == manifest.get("runtimeProviderId").asString)
            val declared = bundle.getAsJsonArray("files").map { it.asJsonObject }
            val downloads = manifest.getAsJsonArray("downloads").map { it.asJsonObject }
            check(declared.isNotEmpty() && declared.size == downloads.size)
            val expected = declared.associateBy { it.get("path").asString }
            check(expected.size == declared.size && downloads.map { it.get("path").asString }.toSet().size == downloads.size)
            for (file in downloads) {
                val path = file.get("path").asString
                check(path.matches(Regex("[A-Za-z0-9._/-]+")) && !path.startsWith('/') && !path.contains('\\') && path.split('/').none { it in listOf("", ".", "..") }) { "Unsafe artifact path" }
                check(path != "installed-manifest.json")
                val original = checkNotNull(expected[path]) { "Undeclared file" }
                check(file.get("size").asLong >= 0 && digestPattern.matches(file.get("sha256").asString))
                check(file.get("size") == original.get("size") && file.get("sha256") == original.get("sha256") && file.get("role") == original.get("role")) { "File metadata mismatch" }
                val fileId = file.get("fileId").asString
                check(fileId.matches(Regex("[A-Za-z0-9_-]+")))
                val url = "/fedops/api/task-releases/tasks/$taskId/device-artifacts/${manifest.get("artifactSetId").asString}/files/$fileId"
                check(file.get("url").asString == url) { "Untrusted delivery URL" }
                check(!url.contains("..") && !url.contains('?') && !url.contains('#') && !url.contains('\\'))
            }
        }
        fun verifyInstalled(root: File, manifest: JsonObject) {
            validate(manifest, manifest.getAsJsonObject("deviceBundle").get("taskId").asString)
            verifyFiles(root, manifest)
        }
        private fun verifyFiles(root: File, manifest: JsonObject) {
            for (entry in manifest.getAsJsonArray("downloads")) {
                val file = entry.asJsonObject
                val local = File(root, file.get("path").asString)
                check(local.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) { "Installed file escaped root" }
                check(local.isFile && local.length() == file.get("size").asLong) { "Cached file missing or truncated" }
                val digest = MessageDigest.getInstance("SHA-256")
                local.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
                check(digest.digest().joinToString("") { "%02x".format(it) } == file.get("sha256").asString) { "Cached checksum mismatch" }
            }
        }
    }
}

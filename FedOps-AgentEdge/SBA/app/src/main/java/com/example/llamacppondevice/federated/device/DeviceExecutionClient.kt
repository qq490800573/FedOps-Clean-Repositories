package com.example.llamacppondevice.federated.device

import kotlinx.coroutines.ensureActive
import com.example.llamacppondevice.federated.fedops.UNIFIED_FLOWER_AUDIENCE
import com.example.llamacppondevice.federated.fedops.configuredFixedFlowerHost
import android.content.Context
import com.example.llamacppondevice.federated.device.status.DeviceInstallationIdentity
import com.example.llamacppondevice.federated.device.status.DeviceSessionScope
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebAuthClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/** A live execution grant is separate from immutable download-only installed manifests. */
class DeviceExecutionClient(private val context: Context,
    private val api: FedOpsWebApiClient = FedOpsWebClientProvider.apiClient) {
    data class Installation(val directory: File, val manifest: JsonObject, val deviceId: String,
        val requireSession: () -> Unit)

    /** Execution and local use resolve the exact installed Release; neither substitutes Current Published. */
    suspend fun installed(taskId: String, releaseId: String): Installation =
        installedForLocalData(taskId, releaseId)

    private data class LocalScope(val scope:SourceDeliveryScope,val root:File,val requireSession:()->Unit)
    data class InstalledModelVersion(val releaseId:String,val artifactSetId:String,val modelVersionId:String,val revision:Int)

    private suspend fun localScope(taskId:String):LocalScope {
        val marker=api.sessionMarker();val profile=api.selectedProfile
        val account=FedOpsWebAuthClient(api).checkSession().userId;api.requireSession(marker)
        val response=api.get("/fedops/api/task-releases/tasks/$taskId/context?view=android")
        check(response.isSuccessful){"LOCAL_TASK_AUTHORITY_UNAVAILABLE: HTTP ${response.code}"}
        val task=JsonParser.parseString(response.body).asJsonObject
        val serverId=localModelAuthority(task,taskId,account)
        val registration=com.example.llamacppondevice.federated.device.status.DevicePresenceClient(context,api)
            .lookup(taskId,account,serverId) ?: error("DEVICE_REGISTRATION_REQUIRED")
        val scope=SourceDeliveryScope(serverId,account,taskId,registration.get("deviceId").asString)
        // Transport profile is not an installation authority. All candidates below
        // still require the exact authenticated server/account/task/device scope.
        val root=File(context.filesDir.canonicalFile,"fedops/published-device-releases/sessions")
        api.requireSession(marker)
        return LocalScope(scope,root){api.requireSession(marker);check(api.selectedProfile==profile){"Local model Server changed"}}
    }

    // Raw user files are private to the authenticated server/account/task/device, not a Release.
    // A raw file is never an installation receipt or a training-ready dataset.
    private fun rawImportRoot(local: LocalScope): File {
        local.requireSession()
        val key = com.google.gson.JsonArray().apply {
            add(local.scope.serverId); add(local.scope.recipientAccountId); add(local.scope.taskId)
            add(checkNotNull(local.scope.deviceId))
        }
        return File(context.filesDir.canonicalFile, "fedops/raw-imports/" + sha(key.toString().toByteArray(Charsets.UTF_8)))
    }
    data class RawUserImport(val file:File,val requireSession:()->Unit,val verifyInstallation:(Installation)->Unit)
    private fun rawUserImport(local:LocalScope,file:File):RawUserImport {
        local.requireSession()
        return RawUserImport(file,local.requireSession){ installed ->
            local.requireSession();installed.requireSession()
            val m=installed.manifest
            check(m.get("serverId").asString==local.scope.serverId && m.get("recipientAccountId").asString==local.scope.recipientAccountId &&
                m.get("taskId").asString==local.scope.taskId && installed.deviceId==local.scope.deviceId) { "RAW_IMPORT_SCOPE_CHANGED" }
        }
    }
    suspend fun stageUserImport(taskId: String, uri: android.net.Uri): RawUserImport {
        val local=localScope(taskId)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val root=rawImportRoot(local)
            context.contentResolver.openInputStream(uri)?.use { input ->
                com.example.llamacppondevice.federated.data.PendingRawImportStore.stage(root,input,local.requireSession)
            } ?: error("DATA_SOURCE_UNREADABLE")
        }.let { rawUserImport(local,it) }
    }
    suspend fun pendingUserImports(taskId: String): List<File> {
        val local=localScope(taskId)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.example.llamacppondevice.federated.data.PendingRawImportStore.list(rawImportRoot(local))
        }.also { local.requireSession() }
    }
    suspend fun pendingUserImport(taskId: String, id: String): RawUserImport {
        val local=localScope(taskId)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.example.llamacppondevice.federated.data.PendingRawImportStore.open(rawImportRoot(local),id)
        }.let { rawUserImport(local,it) }
    }

    private fun localManifests(local:LocalScope):List<Pair<File,JsonObject>> {
        local.requireSession()
        if(!local.root.isDirectory)return emptyList()
        val canonicalRoot=local.root.canonicalFile
        val markers=local.root.walkTopDown().maxDepth(8).onEnter { dir ->
            dir.absoluteFile == dir.canonicalFile && dir.canonicalFile.toPath().startsWith(canonicalRoot.toPath())
        }.filter{it.isFile && it.name=="installed-manifest.json" && it.absoluteFile==it.canonicalFile}.take(129).toList()
        check(markers.size<=128){"LOCAL_MODEL_CATALOG_LIMIT"}
        return markers.mapNotNull {file->
            if(!file.canonicalFile.toPath().startsWith(local.root.canonicalFile.toPath()))return@mapNotNull null
            val m=runCatching{JsonParser.parseString(file.readText()).asJsonObject}.getOrNull()?:return@mapNotNull null
            val release=m.get("releaseId")?.asString ?: return@mapNotNull null
            if(!installedDataScopeMatches(m,local.scope,release,null))return@mapNotNull null
            SourceDeliveryManifest.validateInstalled(m,local.scope)
            file.parentFile!! to m
        }
    }

    /** Installed selection never changes the Task Published pointer or Campaign binding. */
    suspend fun installedModelVersions(taskId:String):List<InstalledModelVersion> {
        val local=localScope(taskId)
        return localManifests(local).map{(_,m)->InstalledModelVersion(m.get("releaseId").asString,
            m.get("artifactSetId").asString,m.get("modelVersionId").asString,m.get("revision").asInt)}.distinct().also{local.requireSession()}
    }

    /** Live entitlement + immutable historical Release + exact installed inventory; no FL gate. */
    suspend fun installedForLocalData(taskId:String,releaseId:String,artifactSetId:String?=null):Installation {
        val local=localScope(taskId)
        var candidates=localManifests(local).filter { (_, manifest) ->
            manifest.get("releaseId").asString == releaseId &&
                (artifactSetId == null || manifest.get("artifactSetId").asString == artifactSetId)
        }
        fun identities() = candidates.map { (_, manifest) ->
            listOf("artifactSetId", "artifactSetManifestSha256", "sourceIdentityDigest", "snapshotDigest")
                .map { manifest.get(it) }
        }.distinct()
        if (artifactSetId == null && identities().size > 1) {
            val scope = local.scope
            val listing = DeviceDownloadRequestClient(api).list(taskId, scope.recipientAccountId,
                checkNotNull(scope.deviceId), releaseId)
            local.requireSession()
            check(listing.get("serverId")?.asString == scope.serverId &&
                listing.get("releaseId")?.asString == releaseId) { "LOCAL_ARTIFACT_SCOPE_MISMATCH" }
            candidates = candidates.filter { (_, manifest) -> currentArtifactMatchesInstallation(listing, manifest) }
        }
        check(candidates.isNotEmpty()) { "INSTALLED_BUNDLE_NOT_FOUND_FOR_CURRENT_SCOPE" }
        check(identities().size == 1) { "INSTALLED_BUNDLE_AMBIGUOUS: exact ArtifactSet identity required" }
        // Repair replaces the authenticated receipt for this request with its latest attempt.
        // Retain prior bundles, but do not let their digest order choose a stale receipt.
        val (directory,manifest)=candidates.sortedWith(
            compareByDescending<Pair<File,JsonObject>> { it.second.get("requestAttempt")?.asInt ?: 0 }
                .thenBy { it.second.get("manifestSha256").asString }
        ).first()
        val response=api.get("/fedops/api/task-releases/tasks/$taskId/releases/$releaseId?view=android")
        check(response.isSuccessful){"LOCAL_RELEASE_UNAVAILABLE: HTTP ${response.code}"}
        val root=JsonParser.parseString(response.body).asJsonObject
        val release=root.getAsJsonObject("release") ?: root
        verifyLocalReleaseBinding(manifest,release)
        SourceDeliveryInstaller.verify(directory,manifest);local.requireSession()
        val installed=Installation(directory,manifest,checkNotNull(local.scope.deviceId),local.requireSession)
        if(manifest.has("requestId")) {
            val access = checkNotNull(modelAccess(installed))
            verifyLocalAccessRecord(access,manifest,installed.deviceId)
            check(access.get("localExecutionAllowed")?.asBoolean == true &&
                access.getAsJsonObject("installedVerification")?.get("manifestSha256") == manifest.get("manifestSha256")) { "LOCAL_INSTALLATION_RECEIPT_REQUIRED" }
        }
        local.requireSession()
        return installed
    }

    suspend fun modelAccess(installation: Installation, snapshotSha256: String? = null, datasetId: String? = null): JsonObject? {
        installation.requireSession()
        val m=installation.manifest
        if(!m.has("requestId"))return null // Historical exact-scoped execution still uses its original gate.
        require((snapshotSha256 == null) == (datasetId == null))
        val query = if (snapshotSha256 == null) "" else {
            require(snapshotSha256.matches(Regex("[a-f0-9]{64}")))
            "?snapshotSha256=$snapshotSha256&datasetId=${android.net.Uri.encode(datasetId)}"
        }
        val response=api.get("/fedops/api/task-releases/tasks/${m.get("taskId").asString}/model-access/${m.get("requestId").asString}/readiness$query",mapOf("X-FedOps-Device-ID" to installation.deviceId))
        installation.requireSession()
        if(!response.isSuccessful)throw com.example.llamacppondevice.federated.device.status.presenceFailure(response,"Model Access readiness")
        return JsonParser.parseString(response.body).asJsonObject.also {row->
            check(row.get("requestId")==m.get("requestId") && row.get("deviceId").asString==installation.deviceId && row.get("accountId")==m.get("recipientAccountId"))
            validateDeliveryProjection(row)
            val b=row.getAsJsonObject("binding")
            for(key in listOf("serverId","taskId","releaseId","artifactSetId","artifactSetManifestSha256"))check(b.get(key)==m.get(key)) { "MODEL_ACCESS_SCOPE_MISMATCH" }
        }
    }
    /** Read evidence for the saved bound snapshot; no payload or raw data leaves the device. */
    suspend fun savedSnapshotEvidence(taskId: String, releaseId: String, selectedDatasetId: String?): JsonObject? {
        val installed = installedForLocalData(taskId, releaseId)
        val manifestDigest = installed.manifest.get("manifestSha256").asString
        val partition = sha(manifestDigest.toByteArray(Charsets.UTF_8))
        val root = File(context.filesDir, "fedops/local-data/$partition")
        val dataset = selectedDatasetId ?: context.getSharedPreferences("fedops-local-datasets", 0)
            .getString(partition, null) ?: return null
        require(dataset.matches(Regex("(health|local)-[a-f0-9]{64}"))) { "SNAPSHOT_ID_INVALID" }
        val descriptor = org.json.JSONObject(File(root, "dataset-$dataset.json").readText())
        require(descriptor.getString("datasetId") == dataset)
        val payload = com.example.llamacppondevice.federated.data.LocalSourceRegistry.payload(root, descriptor.getString("payloadFile"))
        val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val declaration = org.json.JSONObject(File(installed.directory, "contracts/conversion.json").readText())
            com.example.llamacppondevice.federated.data.LocalTensorSnapshot.openBound(
                requireNotNull(root.parentFile), payload, declaration, manifestDigest
            )
        }
        installed.requireSession()
        return modelAccess(installed, snapshot.sha256, dataset)?.getAsJsonObject("dataEvidence")
    }

    private fun reportMatches(report:JsonObject,installation:Installation):Boolean = genericVerificationMatches(report,installation.manifest,installation.deviceId,
        ai.onnxruntime.OrtEnvironment.getEnvironment().version,com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI)

    /** Explicit local diagnostic command; never called by page hydration or FL join. */
    suspend fun generateVerification(installation:Installation,datasetUri:String?,challenge:NativeWitnessChallenge?=null,progress:(String)->Unit):JsonObject {
        check(verificationMutex.tryLock()) { "RUNTIME_VERIFICATION_IN_PROGRESS" }
        var directory:File?=null
        var stage="INSTALLATION_IDENTITY"
        try {
            installation.requireSession();SourceDeliveryInstaller.verify(installation.directory,installation.manifest)
            runtimePreflight(installation)
            stage="LOCAL_DATA";progress(stage)
            check(!datasetUri.isNullOrBlank()) { "MISSING_LOCAL_SAMPLES: prepare a real contract-compatible tensor dataset in Local Data" }
            val declaration=org.json.JSONObject(File(installation.directory,"contracts/conversion.json").readText())
            val opened = com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(context,datasetUri,declaration,installation.manifest.get("manifestSha256").asString)
            val data = opened.provider
            val m=installation.manifest
            val identity=sha((m.get("manifestSha256").asString+opened.sha256+com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI+"generic-ort-device-v1").toByteArray())
            val output=if(challenge==null) File(context.filesDir,"fedops/execution-verification/$identity") else
                File(context.filesDir,"fedops/native-witness/${challenge.id}")
            directory=output
            challenge?.requireLive(System.currentTimeMillis())
            if(challenge!=null)check(!output.exists()){ "NATIVE_CHALLENGE_ALREADY_ATTEMPTED" }
            val existing=File(output,"verification.json")
            if(challenge==null && existing.isFile) {
                val cached=JsonParser.parseString(existing.readText()).asJsonObject
                if(reportMatches(cached,installation)){progress("RUNTIME_VERIFICATION_PASSED (existing exact evidence)");return cached}
            }
            check(output.isDirectory || output.mkdirs())
            val log=JsonObject().apply {
                addProperty("producer","generic-ort-device-v1");addProperty("deviceId",installation.deviceId)
                for(k in listOf("serverId","recipientAccountId","taskId","releaseId","artifactSetId","artifactSetManifestSha256","manifestSha256","deliveryReleaseId"))add(k,m.get(k))
                addProperty("runtimeVersion",ai.onnxruntime.OrtEnvironment.getEnvironment().version)
                addProperty("runtimeAbi",com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI)
                addProperty("datasetSha256",opened.sha256);addProperty("startedAt",java.time.Instant.now().toString())
            }
            val runtime=com.example.llamacppondevice.engine.ManifestOrtTrainingRuntime(installation.directory,data){installation.requireSession()}
            val metrics=runtime.verifyInstallation(output){next->stage=next;progress(next)}
            installation.requireSession();SourceDeliveryInstaller.verify(installation.directory,m)
            log.add("metrics",JsonParser.parseString(metrics.toString()));log.addProperty("status","RUNTIME_VERIFICATION_PASSED")
            val audit=File(output,"runtime-verification.json");audit.writeText(log.toString())
            val evidence=JsonObject().apply {
                addProperty("schemaVersion","1.0.0");add("runtimeProfile",m.get("runtimeProfile"))
                add("checks",JsonObject().apply {for(k in listOf("parameterRoundtrip","forwardBackward","optimizerStep","nonzeroUpdate","optimizerParity"))addProperty(k,true)})
                for(k in listOf("tensorCount","numExamples","loss","inputParametersSha256","updatedParametersSha256"))add(k,log.getAsJsonObject("metrics").get(k))
                addProperty("mappingSha256",sha(File(installation.directory,"contracts/training_parameter_mapping.json").readBytes()))
                addProperty("logSha256",sha(audit.readBytes()))
            }
            val report=log.deepCopy().apply {add("evidence",evidence)}
            val staging=File(output,"verification.tmp");staging.writeText(report.toString());check(staging.renameTo(existing)) { "VERIFICATION_ATOMIC_SAVE_FAILED" }
            challenge?.requireLive(System.currentTimeMillis())
            return report
        } catch(e:Exception) {
            directory?.let { d -> d.mkdirs();File(d,"last-failure.json").writeText(JsonObject().apply {addProperty("status","RUNTIME_VERIFICATION_FAILED");addProperty("stage",stage);addProperty("errorType",e.javaClass.simpleName);addProperty("at",java.time.Instant.now().toString())}.toString()) }
            if(e is kotlinx.coroutines.CancellationException)throw e
            throw IllegalStateException("RUNTIME_VERIFICATION_FAILED [$stage]: ${e.message}",e)
        } finally {verificationMutex.unlock()}
    }
    /** A fresh challenge-bound diagnostic; not a signature, certificate, or execution grant. */
    suspend fun prepareNativeWitness(installation:Installation,datasetUri:String?,progress:(String)->Unit):JsonObject {
        installation.requireSession();runtimePreflight(installation)
        check(!datasetUri.isNullOrBlank()) { "MISSING_LOCAL_SAMPLES" }
        val m=installation.manifest
        val selection=JsonObject().apply {
            addProperty("deviceId",installation.deviceId)
            for(k in listOf("requestId","releaseId","artifactSetId","manifestSha256")) add(k,checkNotNull(m.get(k)))
        }
        val marker=api.sessionMarker()
        val response=api.postJson("/fedops/api/task-releases/tasks/${m.get("taskId").asString}/native-training-evidence/challenge",
            JsonObject().apply{add("selection",selection)}.toString(),mapOf("X-FedOps-Device-ID" to installation.deviceId))
        api.requireSession(marker);installation.requireSession()
        check(response.code==201){"NATIVE_CHALLENGE_UNAVAILABLE: HTTP ${response.code}"}
        val raw=JsonParser.parseString(response.body).asJsonObject
        val challenge=NativeWitnessChallenge(raw.get("challengeId").asString,raw.get("nonce").asString,
            raw.get("createdAt").asLong,raw.get("expiresAt").asLong)
        challenge.requireLive(System.currentTimeMillis())
        check(raw.has("consumedAt") && raw.get("consumedAt").isJsonNull){"NATIVE_CHALLENGE_USED"}
        val binding=raw.getAsJsonObject("scope")
        val bundle=m.getAsJsonObject("deviceBundle")
        val expected=JsonObject().apply {
            for(k in listOf("serverId","taskId","requestId","releaseId","modelVersionId","artifactSetId","manifestSha256","artifactSetManifestSha256","sourceIdentityDigest","snapshotDigest")) add(k,m.get(k))
            add("accountId",m.get("recipientAccountId"));addProperty("deviceId",installation.deviceId)
            add("parameterSignatureFingerprint",bundle.getAsJsonObject("modelContract").get("parameterSignatureFingerprint"))
            addProperty("mappingSha256",sha(File(installation.directory,"contracts/training_parameter_mapping.json").readBytes()))
            add("trainingContractSha256",bundle.getAsJsonObject("trainingContract").get("fingerprint"))
            add("runtimeId",m.getAsJsonObject("runtimeProfile").get("id"));add("runtimeVersion",m.getAsJsonObject("runtimeProfile").get("version"))
            addProperty("optimizerStatePolicy","reset-each-fit")
            addProperty("parameterCount",bundle.getAsJsonObject("modelContract").getAsJsonArray("parameters").size())
        }
        check(binding==expected && expected.entrySet().none{it.value.isJsonNull}){"NATIVE_CHALLENGE_SCOPE_MISMATCH"}
        val report=generateVerification(installation,datasetUri,challenge,progress)
        api.requireSession(marker);installation.requireSession();challenge.requireLive(System.currentTimeMillis())
        val metrics=report.getAsJsonObject("metrics")
        val measurement=NativeWitnessMeasurement(metrics.get("tensorCount").asInt,metrics.get("numExamples").asInt,
            metrics.get("loss").asDouble,metrics.get("inputParametersSha256").asString,metrics.get("updatedParametersSha256").asString)
        measurement.requireValid(expected.get("parameterCount").asInt)
        val candidate=JsonObject().apply {
            addProperty("purpose","unsigned-native-witness-candidate");addProperty("schemaVersion","1.0.0")
            add("challenge",raw);add("selection",selection);add("metrics",metrics)
            addProperty("deviceFlCertified",false);addProperty("executionAuthorized",false);addProperty("productionJoinAllowed",false)
        }
        val folder=File(context.filesDir,"fedops/native-witness/${challenge.id}")
        val pending=File(folder,"candidate.tmp");val dest=File(folder,"candidate.json")
        check(!dest.exists());pending.writeText(candidate.toString());check(pending.renameTo(dest)){"NATIVE_CANDIDATE_SAVE_FAILED"}
        return candidate
    }
    /** Submit an externally signed witness proof for this exact local candidate.
     * The server independently verifies the signature and consumes the challenge.
     * A receipt is not an execution grant or device certification.
     */
    suspend fun submitNativeWitness(installation: Installation, challengeId: String,
                                    proof: JsonObject, signature: String): JsonObject {
        installation.requireSession()
        val marker = api.sessionMarker()
        check(challengeId.matches(Regex("[a-f0-9]{64}"))) { "NATIVE_CHALLENGE_INVALID" }
        check(signature.matches(Regex("[A-Za-z0-9_-]{86}"))) { "NATIVE_SIGNATURE_INVALID" }
        SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
        runtimePreflight(installation)
        val m = installation.manifest
        val file = File(context.filesDir, "fedops/native-witness/$challengeId/candidate.json")
        check(file.isFile && file.length() in 1L..65536L) { "NATIVE_CANDIDATE_UNAVAILABLE" }
        val candidate = JsonParser.parseString(file.readText()).asJsonObject
        check(candidate.get("purpose")?.asString == "unsigned-native-witness-candidate") { "NATIVE_CANDIDATE_INVALID" }
        val raw = candidate.getAsJsonObject("challenge")
        val challenge = NativeWitnessChallenge(raw.get("challengeId").asString, raw.get("nonce").asString,
            raw.get("createdAt").asLong, raw.get("expiresAt").asLong)
        check(challenge.id == challengeId && raw.get("consumedAt")?.isJsonNull == true) { "NATIVE_CHALLENGE_INVALID" }
        challenge.requireLive(System.currentTimeMillis())
        val selection = JsonObject().apply {
            addProperty("deviceId", installation.deviceId)
            for (k in listOf("requestId", "releaseId", "artifactSetId", "manifestSha256")) add(k, checkNotNull(m.get(k)))
        }
        check(candidate.getAsJsonObject("selection") == selection) { "NATIVE_SELECTION_MISMATCH" }
        val scope = raw.getAsJsonObject("scope")
        for (k in listOf("serverId", "taskId", "requestId", "releaseId", "modelVersionId", "artifactSetId", "manifestSha256", "artifactSetManifestSha256", "sourceIdentityDigest", "snapshotDigest"))
            check(scope.get(k) != null && scope.get(k) == m.get(k)) { "NATIVE_SCOPE_CHANGED" }
        check(scope.get("accountId") == m.get("recipientAccountId") && scope.get("deviceId").asString == installation.deviceId) { "NATIVE_SCOPE_CHANGED" }
        val signed = proof.deepCopy()
        check(signed.get("schemaVersion")?.asString == "1.0.0" && signed.get("challengeId")?.asString == challengeId &&
            signed.get("nonce")?.asString == challenge.nonce && signed.getAsJsonObject("scope") == scope) { "NATIVE_PROOF_SCOPE_MISMATCH" }
        val metrics = candidate.getAsJsonObject("metrics")
        val measurement = NativeWitnessMeasurement(metrics.get("tensorCount").asInt, metrics.get("numExamples").asInt,
            metrics.get("loss").asDouble, metrics.get("inputParametersSha256").asString, metrics.get("updatedParametersSha256").asString)
        measurement.requireValid(scope.get("parameterCount").asInt)
        check(signed.get("parameterCount")?.asInt == measurement.tensorCount && signed.get("sampleCount")?.asInt == measurement.sampleCount &&
            signed.get("loss")?.asDouble == measurement.loss && signed.get("initialParametersSha256")?.asString == measurement.initialHash &&
            signed.get("updatedParametersSha256")?.asString == measurement.updatedHash) { "NATIVE_PROOF_MEASUREMENT_MISMATCH" }
        val issuedAt = signed.get("issuedAt").asLong
        check(issuedAt >= challenge.createdAt && issuedAt <= System.currentTimeMillis() && issuedAt < challenge.expiresAt) { "NATIVE_PROOF_TIME_INVALID" }
        api.requireSession(marker); installation.requireSession(); challenge.requireLive(System.currentTimeMillis())
        val response = api.postJson("/fedops/api/task-releases/tasks/${m.get("taskId").asString}/native-training-evidence/verify",
            JsonObject().apply { add("selection", selection); add("proof", signed); addProperty("signature", signature) }.toString(),
            mapOf("X-FedOps-Device-ID" to installation.deviceId))
        api.requireSession(marker); installation.requireSession()
        check(response.code == 200) { "NATIVE_EVIDENCE_VERIFY_FAILED: HTTP ${response.code}" }
        val receipt = JsonParser.parseString(response.body).asJsonObject
        check(receipt.get("schemaVersion")?.asString == "1.0.0" && receipt.get("purpose")?.asString == "native-training-witness-receipt" &&
            receipt.get("challengeId")?.asString == challengeId && receipt.get("witnessId") == signed.get("witnessId") &&
            receipt.getAsJsonObject("scope") == scope && receipt.get("nativeEvidenceVerified")?.asBoolean == true &&
            listOf("deviceFlCertified", "executionAuthorized", "productionJoinAllowed").all { receipt.get(it)?.asBoolean == false } &&
            receipt.get("expiresAt")?.asLong == challenge.expiresAt && receipt.get("verifiedAt").asLong in issuedAt..System.currentTimeMillis()) { "NATIVE_RECEIPT_INVALID" }
        challenge.requireLive(System.currentTimeMillis())
        return receipt
    }
    suspend fun reloadGlobalForProbe(taskId: String, releaseId: String, aggregate: CachedModelArtifact): FloatArray {
        val installation = installedForLocalData(taskId, releaseId)
        installation.requireSession()
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            require(aggregate.file.extension == "pth") { "Global model format unsupported" }
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            aggregate.file.inputStream().buffered().use { input ->
                val buffer = ByteArray(65536)
                while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
            }
            require(hash.digest().joinToString("") { "%02x".format(it) } == aggregate.sha256)
            val parameters = com.example.llamacppondevice.federated.inference.GlobalStateDictionary.load(aggregate.file)
            val declaration = org.json.JSONObject(File(installation.directory, "contracts/conversion.json").readText())
            val shape = com.example.llamacppondevice.engine.checkedTensorShape(declaration.getJSONObject("model").getJSONObject("input").getJSONArray("shape"))
            val count = shape.fold(1) { a, b -> Math.multiplyExact(a, b) }
            require(count in 1..16777216)
            val probe = com.example.llamacppondevice.federated.inference.DeviceFloatInput(longArrayOf(1) + shape.map(Int::toLong).toLongArray(), FloatArray(count))
            com.example.llamacppondevice.federated.inference.InstalledExplicitInference(installation.directory, installation.manifest, inferenceScope(installation)).use {
                it.predict(probe, parameters)
            }
        }
        installation.requireSession()
        require(result.isNotEmpty() && result.all(Float::isFinite))
        return result
    }

    private fun inferenceScope(installation: Installation) = SourceDeliveryScope(
        installation.manifest.get("serverId").asString,
        installation.manifest.get("recipientAccountId").asString,
        installation.manifest.get("taskId").asString, installation.deviceId)

    /** Build means validating the installed model contract and opening a real ORT Session. */
    fun buildLocalAgent(installation: Installation): JsonObject {
        installation.requireSession()
        SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
        com.example.llamacppondevice.federated.inference.InstalledExplicitInference(
            installation.directory, installation.manifest, inferenceScope(installation)).use { }
        installation.requireSession()
        val binding=com.example.llamacppondevice.federated.inference.localAgentBinding(installation.manifest)
        val saved=agentBindingFile(installation);check(saved.parentFile?.isDirectory==true || saved.parentFile?.mkdirs()==true){"AGENT_BINDING_DIRECTORY_FAILED"}
        val pending=File(saved.parentFile,"agent.pending.json");pending.writeText(binding.toString());check(pending.renameTo(saved)){"AGENT_BINDING_COMMIT_FAILED"}
        return JsonObject().apply {
            addProperty("status", "AGENT_BUILT")
            add("toolBinding",binding)
            for (key in listOf("taskId", "releaseId", "modelVersionId", "artifactSetId", "manifestSha256"))
                add(key, installation.manifest.get(key))
            addProperty("ortVersion", ai.onnxruntime.OrtEnvironment.getEnvironment().version)
        }
    }

    private fun agentBindingFile(installation:Installation):File {
        val m=installation.manifest
        val identity=listOf("serverId","recipientAccountId","deviceId","taskId","releaseId","artifactSetId","manifestSha256").joinToString("|"){m.get(it).asString}
        return File(context.filesDir,"fedops/local-agents/${sha(identity.toByteArray())}/agent.json")
    }
    /** Inference on one locally selected sample; no training, network upload, or Campaign. */
    suspend fun testLocalAgent(installation: Installation, datasetUri: String): JsonObject {
        installation.requireSession()
        val bindingFile=agentBindingFile(installation);check(bindingFile.isFile){"AGENT_BUILD_REQUIRED_FOR_SELECTED_MODEL"}
        com.example.llamacppondevice.federated.inference.verifyLocalAgentBinding(JsonParser.parseString(bindingFile.readText()).asJsonObject,installation.manifest)
        val contract = org.json.JSONObject(File(installation.directory, "contracts/conversion.json").readText())
        val opened = com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(context,datasetUri,contract,installation.manifest.get("manifestSha256").asString)
        val provider = opened.provider
        val sample = provider.samples("test").firstOrNull() ?: provider.samples("eval").firstOrNull()
            ?: provider.trainingEpoch().firstOrNull() ?: error("AGENT_TEST_INPUT_MISSING")
        val dimensions = com.example.llamacppondevice.engine.checkedTensorShape(
            contract.getJSONObject("model").getJSONObject("input").getJSONArray("shape"))
        val input = com.example.llamacppondevice.federated.inference.DeviceFloatInput(
            longArrayOf(1) + dimensions.map(Int::toLong).toLongArray(), sample.values.copyOf())
        val prediction = com.example.llamacppondevice.federated.inference.InstalledExplicitInference(
            installation.directory, installation.manifest, inferenceScope(installation)).use { it.predict(input) }
        check(prediction.isNotEmpty() && prediction.all(Float::isFinite)) { "INFERENCE_OUTPUT_INVALID" }
        installation.requireSession()
        SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
        return JsonObject().apply {
            addProperty("status", "INFERENCE_SUCCEEDED")
            addProperty("releaseId", installation.manifest.get("releaseId").asString)
            addProperty("manifestSha256", installation.manifest.get("manifestSha256").asString)
            add("prediction", JsonArray().apply { prediction.forEach { add(it) } })
        }
    }

    suspend fun savedLocalTrainResult(taskId: String, releaseId: String, datasetUri: String): JsonObject? {
        val installed = installedForLocalData(taskId, releaseId)
        val manifest = installed.manifest
        val declaration = org.json.JSONObject(File(installed.directory, "contracts/conversion.json").readText())
        val snapshot = com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(
            context, datasetUri, declaration, manifest.get("manifestSha256").asString)
        val scope = listOf("serverId", "recipientAccountId", "taskId", "releaseId", "artifactSetId", "manifestSha256")
        val result = File(context.filesDir, "fedops/local-train").listFiles().orEmpty().asSequence()
            .map { File(it, "result.json") }.filter { it.isFile }
            .mapNotNull { runCatching { JsonParser.parseString(it.readText()).asJsonObject }.getOrNull() }
            .filter { it.get("status")?.asString == "SUCCEEDED" && scope.all { key -> it.get(key) == manifest.get(key) } &&
                it.get("datasetSha256")?.asString == snapshot.sha256 && it.has("metrics") && it.has("checkpointSha256") }
            .maxByOrNull { java.time.Instant.parse(it.get("completedAt").asString) }
        installed.requireSession()
        return result
    }

    /** Explicit standalone training test. No Campaign, Flower call, or execution grant. */
    suspend fun localTrainTest(installation: Installation, datasetUri: String,
        progress: (String) -> Unit): JsonObject {
        check(verificationMutex.tryLock()) { "LOCAL_TRAIN_IN_PROGRESS" }
        val output = File(context.filesDir, "fedops/local-train/${java.util.UUID.randomUUID()}")
        try {
            installation.requireSession()
            SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
            runtimePreflight(installation)
            check(output.mkdirs()) { "LOCAL_TRAIN_DIRECTORY_FAILED" }
            val copy = File(output, "bundle").apply { check(mkdir()) }
            // Copy only the verified inventory. Never train against installed files.
            for (item in installation.manifest.getAsJsonArray("downloads")) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val path = item.asJsonObject.get("path").asString
                val source = File(installation.directory, path)
                val target = File(copy, path)
                check(target.canonicalFile.toPath().startsWith(copy.canonicalFile.toPath())) { "LOCAL_TRAIN_PATH_INVALID" }
                target.parentFile?.mkdirs()
                source.copyTo(target, overwrite = false)
            }
            File(copy, "installed-manifest.json").writeText(installation.manifest.toString())
            SourceDeliveryInstaller.verify(copy, installation.manifest)
            val declaration = org.json.JSONObject(File(copy, "contracts/conversion.json").readText())
            val opened = com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(context,datasetUri,declaration,installation.manifest.get("manifestSha256").asString)
            val data = opened.provider
            val runtime = com.example.llamacppondevice.engine.ManifestOrtTrainingRuntime(copy, data) {
                installation.requireSession()
            }
            val metrics = runtime.verifyInstallation(File(output, "checkpoints"), evaluateUpdated=true, progress=progress)
            // Recheck live Task entitlement after training; never issue a FIT receipt here.
            val current = installedForLocalData(installation.manifest.get("taskId").asString,
                installation.manifest.get("releaseId").asString, installation.manifest.get("artifactSetId").asString)
            check(current.manifest.get("artifactSetManifestSha256") == installation.manifest.get("artifactSetManifestSha256") && current.manifest.get("sourceIdentityDigest") == installation.manifest.get("sourceIdentityDigest")) {
                "LOCAL_TRAIN_INSTALLATION_CHANGED"
            }
            installation.requireSession()
            SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
            val checkpoint = File(output, "checkpoints/updated.checkpoint")
            check(checkpoint.isFile && checkpoint.length() > 0) { "LOCAL_TRAIN_CHECKPOINT_MISSING" }
            val result = JsonObject().apply {
                addProperty("schemaVersion", "1.0.0")
                addProperty("status", "SUCCEEDED")
                addProperty("mode", "standalone-one-source-batch")
                for (key in listOf("serverId", "recipientAccountId", "taskId", "releaseId", "artifactSetId", "manifestSha256"))
                    add(key, installation.manifest.get(key))
                addProperty("datasetSha256", opened.sha256)
                addProperty("checkpointSha256", sha(checkpoint.readBytes()))
                addProperty("completedAt", java.time.Instant.now().toString())
                add("metrics", JsonParser.parseString(metrics.toString()))
            }
            val pending = File(output, "result.pending.json")
            pending.writeText(result.toString())
            check(pending.renameTo(File(output, "result.json"))) { "LOCAL_TRAIN_RESULT_COMMIT_FAILED" }
            return result
        } catch (error: Exception) {
            if (output.isDirectory) File(output, "failure.json").writeText(JsonObject().apply {
                addProperty("status", if (error is kotlinx.coroutines.CancellationException) "CANCELLED" else "FAILED")
                addProperty("errorType", error.javaClass.simpleName)
            }.toString())
            throw error
        } finally { verificationMutex.unlock() }
    }

    suspend fun localTrainFull(installation: Installation, datasetUri: String,
        progress: (String) -> Unit): JsonObject {
        check(verificationMutex.tryLock()) { "LOCAL_TRAIN_IN_PROGRESS" }
        val output = File(context.filesDir, "fedops/local-train/${java.util.UUID.randomUUID()}")
        try {
            installation.requireSession()
            SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
            runtimePreflight(installation)
            check(output.mkdirs()) { "LOCAL_TRAIN_DIRECTORY_FAILED" }
            val copy = File(output, "bundle").apply { check(mkdir()) }
            // Copy only the verified inventory. Never train against installed files.
            for (item in installation.manifest.getAsJsonArray("downloads")) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val path = item.asJsonObject.get("path").asString
                val source = File(installation.directory, path)
                val target = File(copy, path)
                check(target.canonicalFile.toPath().startsWith(copy.canonicalFile.toPath())) { "LOCAL_TRAIN_PATH_INVALID" }
                target.parentFile?.mkdirs()
                source.copyTo(target, overwrite = false)
            }
            File(copy, "installed-manifest.json").writeText(installation.manifest.toString())
            SourceDeliveryInstaller.verify(copy, installation.manifest)
            val declaration = org.json.JSONObject(File(copy, "contracts/conversion.json").readText())
            val opened = com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(context,datasetUri,declaration,installation.manifest.get("manifestSha256").asString)
            val data = opened.provider
            val runtime = com.example.llamacppondevice.engine.ManifestOrtTrainingRuntime(copy, data) {
                installation.requireSession()
            }
            val metrics = runtime.trainStandalone(File(output, "checkpoints"), progress=progress)
            // Recheck live Task entitlement after training; never issue a FIT receipt here.
            val current = installedForLocalData(installation.manifest.get("taskId").asString,
                installation.manifest.get("releaseId").asString, installation.manifest.get("artifactSetId").asString)
            check(current.manifest.get("artifactSetManifestSha256") == installation.manifest.get("artifactSetManifestSha256") && current.manifest.get("sourceIdentityDigest") == installation.manifest.get("sourceIdentityDigest")) {
                "LOCAL_TRAIN_INSTALLATION_CHANGED"
            }
            installation.requireSession()
            SourceDeliveryInstaller.verify(installation.directory, installation.manifest)
            val checkpoint = File(output, "checkpoints/updated.checkpoint")
            check(checkpoint.isFile && checkpoint.length() > 0) { "LOCAL_TRAIN_CHECKPOINT_MISSING" }
            val result = JsonObject().apply {
                addProperty("schemaVersion", "1.0.0")
                addProperty("status", "SUCCEEDED")
                addProperty("mode", "standalone-full-source-epochs")
                for (key in listOf("serverId", "recipientAccountId", "taskId", "releaseId", "artifactSetId", "manifestSha256"))
                    add(key, installation.manifest.get(key))
                addProperty("datasetSha256", opened.sha256)
                addProperty("checkpointSha256", sha(checkpoint.readBytes()))
                addProperty("completedAt", java.time.Instant.now().toString())
                add("metrics", JsonParser.parseString(metrics.toString()))
            }
            val pending = File(output, "result.pending.json")
            pending.writeText(result.toString())
            check(pending.renameTo(File(output, "result.json"))) { "LOCAL_TRAIN_RESULT_COMMIT_FAILED" }
            return result
        } catch (error: Exception) {
            if (output.isDirectory) File(output, "failure.json").writeText(JsonObject().apply {
                addProperty("status", if (error is kotlinx.coroutines.CancellationException) "CANCELLED" else "FAILED")
                addProperty("errorType", error.javaClass.simpleName)
            }.toString())
            throw error
        } finally { verificationMutex.unlock() }
    }

    companion object {
        private val verificationMutex=kotlinx.coroutines.sync.Mutex()
        private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    }
    fun hasVerification(installation:Installation):Boolean {
        installation.requireSession()
        val root=File(context.filesDir,"fedops/execution-verification")
        return root.isDirectory && root.walkTopDown().filter{it.name=="verification.json"}.any {file->
            runCatching{reportMatches(JsonParser.parseString(file.readText()).asJsonObject,installation)}.getOrDefault(false)
        }
    }
    fun runtimePreflight(installation:Installation):JsonObject {
        installation.requireSession()
        val env=ai.onnxruntime.OrtEnvironment.getEnvironment()
        check(env.isTrainingEnabled) { "ORT_TRAINING_API_UNAVAILABLE" }
        SourceDeliveryManifest.validateRuntime(installation.manifest,com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI,env.version)
        val mapping=JsonParser.parseString(File(installation.directory,"contracts/training_parameter_mapping.json").readText()).asJsonObject
        val model=installation.manifest.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
        val expected=model.getAsJsonArray("parameters");val parameters=mapping.getAsJsonArray("parameters")
        check(parameters.size()>0 && parameters.size()==expected.size()) { "PARAMETER_CONTRACT_MISMATCH" }
        parameters.forEachIndexed {index,item->val p=item.asJsonObject;val e=expected[index].asJsonObject
            check(p.get("index").asInt==index && p.get("sourceName")==e.get("name") && p.get("shape")==e.get("shape") && p.get("dtype")==e.get("dtype")) { "PARAMETER_CONTRACT_MISMATCH" }
        }
        for(name in listOf("data.json","preprocessing.json","training.json","conversion.json","generic_parameter_contract.json"))check(File(installation.directory,"contracts/$name").isFile) { "RUNTIME_CONTRACT_MISSING: $name" }
        return JsonObject().apply {addProperty("trainingApiAvailable",true);addProperty("ortVersion",env.version);addProperty("contractFilesVerified",true);addProperty("executionCertified",false)}
    }
    suspend fun status(installation: Installation): JsonObject? {
        installation.requireSession()
        val m = installation.manifest
        val response = api.get("/fedops/api/task-releases/tasks/${m.get("taskId").asString}/execution-authorizations")
        installation.requireSession()
        check(response.isSuccessful) { "Execution status lookup failed (HTTP ${response.code})" }
        val rows = matchingExecutionRows(JsonParser.parseString(response.body).asJsonObject.getAsJsonArray("items").map { it.asJsonObject },m,installation.deviceId)
        val active = rows.firstOrNull { it.get("executionAuthorized").asBoolean && it.get("scopeValid").asBoolean }
        return if (active != null) requireExecution(installation) else rows.maxByOrNull { it.get("revision")?.asInt ?: 0 }
    }

    /** Request a fresh, server-issued, single-use grant. Never log or persist the bearer. */
    suspend fun requestFlowerJoinToken(installation: Installation, expectedHost: String,
        expectedRuntimeKey: String, expectedCampaignRunId: String): String {
        installation.requireSession()
        val marker = api.sessionMarker()
        val m = installation.manifest
        check(m.get("runtimeKey")?.asString == expectedRuntimeKey && expectedCampaignRunId.isNotBlank()) {
            "FLOWER_JOIN_SCOPE_MISMATCH"
        }
        val prefix = "rt-${sha(expectedRuntimeKey.toByteArray(Charsets.UTF_8)).take(12)}-${sha(expectedCampaignRunId.toByteArray(Charsets.UTF_8)).take(12)}."
        val dynamic = expectedHost.startsWith(prefix) && expectedHost.length <= 253 &&
            expectedHost.matches(Regex("[a-z0-9.-]+"))
        val fixed = expectedHost == configuredFixedFlowerHost(api.selectedProfile.canonicalBaseUrl)
        check(dynamic || fixed) { "FLOWER_JOIN_HOST_MISMATCH" }
        val taskId = checkNotNull(m.get("taskId")).asString
        check(taskId.matches(Regex("[a-fA-F0-9]{24}"))) { "FLOWER_JOIN_TASK_INVALID" }
        val selection = JsonObject().apply {
            addProperty("deviceId", installation.deviceId)
            for (k in listOf("requestId", "releaseId", "artifactSetId", "manifestSha256")) {
                add(k, checkNotNull(m.get(k)))
            }
        }
        api.requireSession(marker); installation.requireSession()
        val response = api.postJson("/fedops/api/task-releases/tasks/$taskId/flower-join-token",
            selection.toString(), mapOf("X-FedOps-Device-ID" to installation.deviceId))
        api.requireSession(marker); installation.requireSession()
        if (response.code != 201) {
            // Read only the known policy code; grant bodies may contain credentials.
            if (isClosedFlowerJoinResponse(response.code, response.body)) throw FlowerJoinWindowClosed()
            error("FLOWER_JOIN_GRANT_UNAVAILABLE: HTTP ${response.code}")
        }
        // Suppress response-body/parser exception messages: they may contain credentials.
        val grant = try { JsonParser.parseString(response.body).asJsonObject }
            catch (_: Exception) { error("FLOWER_JOIN_GRANT_INVALID") }
        val token = try {
            check(grant.get("schemaVersion").asString == "1.0.0" &&
                grant.get("purpose").asString == "flower-join-once" &&
                grant.get("host").asString == expectedHost && grant.get("port").asInt == 443)
            val audience = grant.get("audience")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            check(if (fixed && !dynamic) audience == UNIFIED_FLOWER_AUDIENCE else !grant.has("audience"))
            val now = java.time.Instant.now()
            val expires = java.time.Instant.parse(grant.get("expiresAt").asString)
            check(expires.isAfter(now.plusSeconds(5)) && !expires.isAfter(now.plusSeconds(60)))
            grant.get("token").asString.also { check(it.matches(Regex("fj1_[A-Za-z0-9_-]{43}"))) }
        } catch (_: Exception) { error("FLOWER_JOIN_GRANT_INVALID") }
        api.requireSession(marker); installation.requireSession()
        return token
    }

    suspend fun requireExecution(installation: Installation): JsonObject {
        installation.requireSession()
        val m = installation.manifest
        if (!m.has("requestId")) {
            // Keep historical execution behavior fail-closed.
            return checkInstalledExecution(api,m,installation.deviceId,installation.requireSession)
        }
        val checked = checkNotNull(modelAccess(installation))
        check(checked.get("localExecutionAllowed")?.asBoolean == true &&
            checked.getAsJsonObject("modelAccess")?.get("state")?.asString == "INSTALLED_VERIFIED") {
            "LOCAL_INSTALLATION_NOT_VERIFIED"
        }
        val fields = listOf("deviceId" to installation.deviceId) +
            listOf("requestId","releaseId","artifactSetId","manifestSha256").map { k ->
                k to checkNotNull(m.get(k)) { "ANDROID_ADMISSION_IDENTITY_MISSING_$k" }.asString
            }
        val params = fields.joinToString("&") { (k,v) ->
            java.net.URLEncoder.encode(k,"UTF-8") + "=" + java.net.URLEncoder.encode(v,"UTF-8")
        }
        val endpoint = "/fedops/api/task-releases/tasks/${m.get("taskId").asString}/android-fl-admission?$params"
        val marker = api.sessionMarker()
        val response = api.get(endpoint,mapOf("X-FedOps-Device-ID" to installation.deviceId))
        api.requireSession(marker); installation.requireSession()
        check(response.isSuccessful) { "ANDROID_FL_ADMISSION_HTTP_${response.code}" }
        val admission = JsonParser.parseString(response.body).asJsonObject
        for (key in listOf("taskId","requestId","releaseId","artifactSetId","manifestSha256")) {
            check(admission.get(key) == m.get(key)) { "ANDROID_FL_ADMISSION_SCOPE_MISMATCH_$key" }
        }
        check(admission.get("deviceId")?.asString == installation.deviceId &&
            admission.get("purpose")?.asString == "android-fl-admission-observation") {
            "ANDROID_FL_ADMISSION_SCOPE_MISMATCH_DEVICE"
        }
        if (admission.get("authorizationMode")?.asString == "standard-account") {
            check(admission.get("status")?.asString == "ADMISSION_READY" &&
                admission.get("admissionReady")?.asBoolean == true &&
                admission.get("executionAuthorized")?.asBoolean == false &&
                admission.get("executionBlockReason")?.asString == "FLOWER_JOIN_GRANT_REQUIRED" &&
                !admission.get("campaignRunId")?.asString.isNullOrBlank()) {
                "ANDROID_STANDARD_ADMISSION_BLOCKED"
            }
            // Preflight only. The separate one-use TLS Join grant is still mandatory.
            return admission
        }
        if(admission.get("status")?.asString=="ADMISSION_READY" && admission.get("executionAuthorized")?.asBoolean!=true) {
            error("ANDROID_FL_CERTIFICATION_REQUIRED: Admission ready is not execution authorization")
        }
        if (admission.get("status")?.asString != "EXECUTION_READY" ||
            admission.get("executionAuthorized")?.asBoolean != true) {
            val reasons = admission.getAsJsonArray("reasonCodes")?.joinToString(",") { it.asString }
                ?.take(250) ?: "UNKNOWN"
            error("ANDROID_FL_ADMISSION_BLOCKED: $reasons")
        }
        check(!admission.get("campaignRunId")?.asString.isNullOrBlank() &&
            (admission.get("flowerPort")?.asInt ?: -1) in 1..65535) {
            "ANDROID_FL_ADMISSION_CAMPAIGN_UNAVAILABLE"
        }
        return admission
    }

    suspend fun submitLatestVerification(installation: Installation): JsonObject {
        installation.requireSession()
        check(!installation.manifest.has("requestId")){"NATIVE_WITNESS_REQUIRED_FOR_CURRENT_DELIVERY"}
        val reports = File(context.filesDir, "fedops/execution-verification").walkTopDown()
            .filter { it.name == "verification.json" }.map { it to JsonParser.parseString(it.readText()).asJsonObject }
            .filter { (_, report) -> reportMatches(report,installation) }
            .sortedByDescending { (file, _) -> file.lastModified() }.toList()
        val report = checkNotNull(reports.firstOrNull()?.second) { "Run Native ORT device verification for this exact installation first" }
        val evidence = report.getAsJsonObject("evidence")
        check(evidence.getAsJsonObject("checks").entrySet().all { it.value.asBoolean }) { "Device verification has unfinished or failed checks; cannot request certification" }
        return submitExecutionEvidence(api,installation.manifest,installation.deviceId,evidence,installation.requireSession).also {
            // An already-approved duplicate still requires a fresh server execution check.
            if(it.get("executionAuthorized")?.asBoolean==true) requireExecution(installation)
        }
    }
}

internal fun matchingExecutionRows(rows: List<JsonObject>, m: JsonObject, deviceId: String): List<JsonObject> = rows.filter {
    val b = it.getAsJsonObject("binding")
    b.get("deviceId")?.asString == deviceId &&
        listOf("serverId", "taskId", "releaseId", "deliveryReleaseId", "artifactSetId", "artifactSetManifestSha256", "manifestSha256", "runtimeProfile").all { key -> b.get(key) == m.get(key) } &&
        b.get("participantId") == m.get("recipientAccountId") && b.get("deliveryBindingSha256") == m.get("bindingSha256")
}
internal fun executionGrantReason(rows: List<JsonObject>): String {
    if (rows.isEmpty()) return "No execution grant matches the current Server/Account/Task/Release/Device/Artifact scope."
    val row = rows.maxByOrNull { it.get("revision")?.asInt ?: 0 }!!
    if (row.get("scopeValid")?.asBoolean != true) return "Execution scope is no longer valid: ${row.get("scopeError")}. Submit current verification for Owner review."
    return when(row.get("status")?.asString) {
        "authorized" -> "Execution grant expired at ${row.get("expiresAt")}. Submit verification again; Owner certification and authorization are required."
        "revoked" -> "Execution grant was revoked. A current verification requires Owner review."
        "reported" -> "Verification submitted; Owner certification and authorization are pending."
        "certified" -> "Device certified; Owner execution authorization is pending."
        else -> "No current Owner-approved execution grant."
    }
}

internal fun genericVerificationMatches(report:JsonObject,m:JsonObject,deviceId:String,version:String,abi:String):Boolean = runCatching {
    report.get("producer")?.asString=="generic-ort-device-v1" && report.get("status")?.asString=="RUNTIME_VERIFICATION_PASSED" &&
    report.get("deviceId")?.asString==deviceId &&
    listOf("serverId","recipientAccountId","taskId","releaseId","artifactSetId","artifactSetManifestSha256","manifestSha256","deliveryReleaseId").all { m.has(it) && report.get(it)==m.get(it) } &&
    report.get("runtimeVersion")?.asString==version && report.get("runtimeAbi")?.asString==abi &&
    report.getAsJsonObject("evidence").getAsJsonObject("checks").let { checks ->
        checks.keySet()==setOf("parameterRoundtrip","forwardBackward","optimizerStep","nonzeroUpdate","optimizerParity") && checks.entrySet().all { it.value.asBoolean }
    }
}.getOrDefault(false)

internal fun installedDataScopeMatches(m:JsonObject,scope:SourceDeliveryScope,releaseId:String,artifactId:String?):Boolean = runCatching {
    m.get("serverId").asString==scope.serverId && m.get("recipientAccountId").asString==scope.recipientAccountId &&
    m.get("taskId").asString==scope.taskId && m.get("releaseId").asString==releaseId &&
    m.get("deviceId").asString==scope.deviceId && (artifactId==null || m.get("artifactSetId").asString==artifactId)
}.getOrDefault(false)

/** Existing execution-authorizations list/check API; the server remains the authority. */
internal suspend fun checkInstalledExecution(api:FedOpsWebApiClient,m:JsonObject,deviceId:String,
 requireSession:()->Unit):JsonObject {
 val marker=api.sessionMarker()
 fun guard(){api.requireSession(marker);requireSession()}
 guard()
        val root = "/fedops/api/task-releases/tasks/${m.get("taskId").asString}/execution-authorizations"
        val response = api.getSession(root,marker)
        check(response.isSuccessful) { "Execution authorization lookup failed (HTTP ${response.code})" }
        guard()
        val rows = JsonParser.parseString(response.body).asJsonObject.getAsJsonArray("items").map { it.asJsonObject }
        val matching = matchingExecutionRows(rows, m, deviceId)
        val candidates = matching.filter { it.get("executionAuthorized").asBoolean && it.get("scopeValid").asBoolean }
        check(candidates.isNotEmpty()) { executionGrantReason(matching) }
        // Any matching live grant is acceptable; each is exact scoped and the server rechecks it below.
        val selected = candidates.first()
        val body = JsonObject().apply {
            addProperty("deviceId", deviceId)
            for (key in listOf("deliveryReleaseId", "releaseId", "manifestSha256")) add(key, m.get(key))
            add("bindingSha256", selected.get("bindingSha256"))
        }
        val checked = api.postSessionJson("$root/${selected.get("executionId").asString}/check",body.toString(),marker)
        guard()
        check(checked.isSuccessful) { "Execution permission denied (HTTP ${checked.code})" }
        return JsonParser.parseString(checked.body).asJsonObject.also {
            check(it.get("executionAuthorized")?.asBoolean==true && it.get("status")?.asString=="authorized" &&
                hasAcceptedExecutionEvidence(it) &&
                it.get("executionId")==selected.get("executionId") && it.get("bindingSha256")==selected.get("bindingSha256")) { "EXECUTION_CHECK_REJECTED" }
            check(matchingExecutionRows(listOf(it),m,deviceId).size==1) { "EXECUTION_CHECK_SCOPE_MISMATCH" }
            check(java.time.Instant.parse(it.get("expiresAt").asString).isAfter(java.time.Instant.now())) { "EXECUTION_CHECK_EXPIRED" }
        }
}

/** Submit saved verification evidence, never approve it; retries keep the installed files/report. */
internal suspend fun submitExecutionEvidence(api:FedOpsWebApiClient,m:JsonObject,deviceId:String,
 evidence:JsonObject,requireSession:()->Unit):JsonObject {
 val marker=api.sessionMarker();requireSession()
 val body=JsonObject().apply {
  addProperty("deviceId",deviceId);add("deliveryReleaseId",m.get("deliveryReleaseId"));add("manifestSha256",m.get("manifestSha256"));add("evidence",evidence)
 }
 val response=api.postSessionJson("/fedops/api/task-releases/tasks/${m.get("taskId").asString}/execution-authorizations",body.toString(),marker)
 api.requireSession(marker);requireSession()
 if(!response.isSuccessful) {
  val code=runCatching{JsonParser.parseString(response.body).asJsonObject.get("code")?.asString}.getOrNull()
   ?.takeIf{it.matches(Regex("[A-Z][A-Z0-9_]{0,100}"))}?:"EXECUTION_REQUEST_REJECTED"
  error("REPORT_SUBMISSION_FAILED — Runtime verification remains PASSED. HTTP ${response.code} / $code. Retry saved evidence; execution remains blocked pending review.")
 }
 return JsonParser.parseString(response.body).asJsonObject.also {
  check(matchingExecutionRows(listOf(it),m,deviceId).size==1){"EXECUTION_REPORT_SCOPE_MISMATCH"}
 }
}


internal fun hasAcceptedExecutionEvidence(result: JsonObject): Boolean =
    when (result.get("deviceCertification")?.asString) {
        "owner-certified" -> true
        "server-validated-device-evidence" ->
            result.get("evidenceTrust")?.asString == "device-reported-technical-validation"
        else -> false
    }

internal class FlowerJoinWindowClosed : IllegalStateException("FLOWER_JOIN_DISABLED")

internal fun isClosedFlowerJoinResponse(status: Int, body: String): Boolean =
    status == 503 && runCatching { JsonParser.parseString(body).asJsonObject.get("code")?.asString }.getOrNull() == "FLOWER_JOIN_DISABLED"

package com.example.llamacppondevice.federated.fedops

import com.example.llamacppondevice.BuildConfig
import com.example.llamacppondevice.federated.task.FedOpsTaskRepository
import com.example.llamacppondevice.federated.web.FedOpsApiException
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import com.example.llamacppondevice.federated.web.FedOpsServerProfile
import com.example.llamacppondevice.federated.web.TransportSecurityPolicy
import org.json.JSONObject
import java.net.URI

/** Runtime discovery uses the same authenticated Participation API as Task selection.
 * The Manager is an internal Backend integration, never a second Android origin.
 */
class FedOpsHttpClient(
    private val registryTaskId: () -> String,
    private val expectedReleaseId: () -> String,
    private val api: FedOpsWebApiClient = FedOpsWebClientProvider.apiClient,
    private val participantIdentity: suspend () -> ParticipantDeviceIdentity? = { null },
    private val flowerEndpointProof: suspend () -> FlowerEndpointProof? = { null }
) {
    private var protocol: MainRunProtocol? = null
    private val participantSessions = ParticipantSessionClient(api)
    private var participantSession: ParticipantSessionGrant? = null
    fun currentParticipantSession(): ParticipantSessionGrant? = participantSession
    fun currentProtocol(): MainRunProtocol? = protocol
    internal fun permitsFixedFlowerEndpoint(host: String): Boolean =
        host == configuredFixedFlowerHost(api.selectedProfile.canonicalBaseUrl)
    /** Ordinary status queries must not create a Session or send heartbeats. */
    suspend fun getRuntimeStatus(taskId: String, deviceMac: String, observeOnly: Boolean = false): FedOpsRuntimeStatus =
        runtimeStatus(taskId, deviceMac, join = false, observeOnly = observeOnly)

    /** Only the explicit Start FL worker may acquire/renew participation. */
    suspend fun joinRuntime(taskId: String, deviceMac: String): FedOpsRuntimeStatus =
        runtimeStatus(taskId, deviceMac, join = true)

    private suspend fun runtimeStatus(taskId: String, deviceMac: String, join: Boolean, observeOnly: Boolean = false): FedOpsRuntimeStatus {
        val marker = api.sessionMarker()
        val profile = api.selectedProfile
        val registryId = registryTaskId()
        val releaseId = expectedReleaseId()
        val manifest = try {
            FedOpsTaskRepository(api).getParticipationManifest(registryId)
        } catch (error: FedOpsApiException) {
            throw FedOpsApiException(error.statusCode, "Runtime Status HTTP ${error.statusCode}: ${error.message}")
        }
        api.requireSession(marker)
        check(manifest.registryTaskId == registryId && manifest.runtimeKey == taskId && manifest.releaseId == releaseId) {
            "Runtime Status scope changed; refresh Task participation."
        }
        if (observeOnly && !join) {
            return FedOpsRuntimeStatus(manifest.campaignRunStatus == "running" && manifest.serverReady == true,
                manifest.targetGlobalModelVersion ?: manifest.registryModelVersion ?: -1, null,
                manifest.campaignRunId, manifest.campaignRunStatus, "OBSERVATION_ONLY")
        }
        check(manifest.participationStatus == "approved") { "Runtime Status requires approved participation." }
        // A historical completed/stopped Run is not a joinable server, even if its Pod remains Ready.
        if(manifest.campaignRunStatus !in setOf("running","starting") || manifest.campaignRunId.isNullOrBlank()) {
            protocol=null;participantSession=null
            return FedOpsRuntimeStatus(false,manifest.targetGlobalModelVersion ?: manifest.registryModelVersion ?: -1,null,manifest.campaignRunId,manifest.campaignRunStatus)
        }
        val server = JSONObject(checkNotNull(manifest.serverJson) { "Runtime Status response has no server snapshot." })
        val ready = checkNotNull(manifest.serverReady) { "Runtime Status response has no readiness observation." }
        val execution=manifest.executionJson?.let(::JSONObject)
        // Reject unsupported execution before creating a telemetry-only Session.
        // That Session is not a Flower/FIT credential and cannot authorize this protocol.
        if(join && execution?.optString("protocol")=="verified-campaign-v2") {
            protocol=null;participantSession=null
            error("PARTICIPATION_PROTOCOL_UNSUPPORTED: verified-campaign-v2 has no paired Backend contract")
        }
        if(join && manifest.participantSessionRequired) {
            val identity=checkNotNull(participantIdentity()) { "PARTICIPANT_DEVICE_IDENTITY_REQUIRED" }
            participantSession=participantSessions.join(manifest,identity)
            api.requireSession(marker)
        }
        val modelVersion = server.optJSONObject("campaignRun")?.optInt("model_version", -1) ?: -1
        // Development routes remain as they are. Production NEVER substitutes
        // API host + an internal Manager port for a verified Gateway endpoint.
        if (profile.transportSecurityPolicy != TransportSecurityPolicy.HTTPS_ONLY) {
            val address = runtimeFlowerAddress(profile.canonicalBaseUrl, server)
            return FedOpsRuntimeStatus(ready && manifest.campaignRunStatus=="running" && address!=null,
                modelVersion, address, manifest.campaignRunId, manifest.campaignRunStatus)
        }
        if (!ready || manifest.campaignRunStatus != "running") {
            return FedOpsRuntimeStatus(false, modelVersion, null, manifest.campaignRunId,
                manifest.campaignRunStatus, "FLOWER_RUNTIME_NOT_READY")
        }
        val proof = flowerEndpointProof()
            ?: return FedOpsRuntimeStatus(false, modelVersion, null, manifest.campaignRunId,
                manifest.campaignRunStatus, "FLOWER_INSTALLATION_PROOF_REQUIRED")
        // Profile is a local connection identifier, not the authority issuing the bundle.
        val account = com.example.llamacppondevice.federated.web.FedOpsWebAuthClient(api).checkSession(marker).userId
        val contextResponse = api.get("/fedops/api/task-releases/tasks/$registryId/context?view=android")
        api.requireSession(marker)
        check(contextResponse.isSuccessful) { "FLOWER_TASK_AUTHORITY_UNAVAILABLE" }
        val authority = com.example.llamacppondevice.federated.device.localModelAuthority(
            com.google.gson.JsonParser.parseString(contextResponse.body).asJsonObject, registryId, account)
        check(proof.taskId == registryId) { "FLOWER_INSTALLATION_TASK_MISMATCH" }
        check(proof.runtimeKey == taskId) { "FLOWER_INSTALLATION_RUNTIME_MISMATCH" }
        check(proof.releaseId == releaseId) { "FLOWER_INSTALLATION_RELEASE_MISMATCH" }
        check(proof.serverId == authority && api.selectedProfile == profile) { "FLOWER_INSTALLATION_SERVER_MISMATCH" }
        val fields = linkedMapOf(
            "deviceId" to proof.deviceId,
            "requestId" to proof.requestId,
            "releaseId" to proof.releaseId,
            "artifactSetId" to proof.artifactSetId,
            "manifestSha256" to proof.manifestSha256
        )
        check(proof.deviceId.matches(Regex("device-[a-fA-F0-9]{64}")) &&
            proof.requestId.matches(Regex("download-[a-fA-F0-9]{64}")) &&
            proof.manifestSha256.matches(Regex("[a-fA-F0-9]{64}")) &&
            proof.artifactSetId.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
            releaseId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            "FLOWER_INSTALLATION_PROOF_INVALID"
        }
        val query = fields.entries.joinToString("&") { (key,value) ->
            "$key=" + java.net.URLEncoder.encode(value, "UTF-8")
        }
        api.requireSession(marker)
        val response = api.get(
            "/fedops/api/task-releases/tasks/$registryId/flower-endpoint?$query",
            mapOf("X-FedOps-Device-ID" to proof.deviceId)
        )
        api.requireSession(marker)
        // A 503 is the expected safe state until Gateway/TLS/Join checks pass.
        if (response.code == 503) {
            val code = runCatching { JSONObject(response.body).optString("code") }.getOrNull()
            if (code == "FLOWER_ENDPOINT_GATEWAY_NOT_VERIFIED") {
                return FedOpsRuntimeStatus(false, modelVersion, null, manifest.campaignRunId,
                    manifest.campaignRunStatus, code, JSONObject(response.body).optString("publicationReason"))
            }
        }
        if (!response.isSuccessful) {
            val code = runCatching { JSONObject(response.body).optString("code") }.getOrNull()
                ?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,100}")) }
                ?: "FLOWER_ENDPOINT_HTTP_${response.code}"
            throw FedOpsApiException(response.code, code)
        }
        val runId = checkNotNull(manifest.campaignRunId) { "FLOWER_RUN_MISSING" }
        val location = validateFlowerLocation(response.body, registryId, taskId, runId,
            releaseId, proof.artifactSetId, configuredFixedFlowerHost(profile.canonicalBaseUrl))
        // READY is transport eligibility only. Ordinary status reads never start a session.
        // The explicit Join worker must still obtain a fresh one-use TLS grant before Join.
        return FedOpsRuntimeStatus(join, modelVersion, location.address,
            manifest.campaignRunId, manifest.campaignRunStatus, location.observedStatus)
    }
}

/** Use the selected origin's host and the server-discovered port, including USB reverse.
 * Never substitute a fixed Flower port or an unrelated LAN host.
 */
internal fun runtimeFlowerAddress(selectedBaseUrl: String, server: JSONObject): String? {
    val port = server.optInt("port", -1)
    if (port !in 1..65535) return null
    val host = URI(selectedBaseUrl).host ?: return null
    return "$host:$port"
}

/** Debug routing preserves the discovered port and all authenticated Run bindings.
 * The operator must forward that exact port; production keeps the discovered host.
 */
internal fun mainRuntimeFlowerAddress(profile: FedOpsServerProfile, endpoint: String?, debug: Boolean): String? {
    if(endpoint==null)return null
    if (endpoint.startsWith("grpcs://")) {
        val secure = URI(endpoint)
        require(profile.transportSecurityPolicy == TransportSecurityPolicy.HTTPS_ONLY &&
            secure.host != null && secure.port == 443 && secure.rawUserInfo == null &&
            secure.rawQuery == null && secure.rawFragment == null &&
            secure.rawPath.orEmpty().isEmpty()) { "Invalid TLS Runtime endpoint" }
        return endpoint
    }
    val uri=URI("grpc://$endpoint")
    require(uri.host!=null && uri.port in 1..65535 && uri.rawUserInfo==null && uri.rawQuery==null && uri.rawFragment==null && uri.rawPath.orEmpty().isEmpty()) { "Invalid discovered Runtime endpoint" }
    return if(debug && profile.transportSecurityPolicy in setOf(TransportSecurityPolicy.TRUSTED_DEBUG_HTTP,TransportSecurityPolicy.DEBUG_USB))
        runtimeFlowerAddress(profile.canonicalBaseUrl,JSONObject().put("port",uri.port)) else endpoint
}

data class FedOpsRuntimeStatus(val ready: Boolean, val globalModelVersion: Int, val flowerAddress: String?, val campaignRunId: String? = null, val campaignRunStatus: String? = null, val flowerEndpointStatus: String? = null, val publicationReason: String? = null)


/** Installation-scoped, read-only discovery request. A receipt is NOT a Flower Join token. */
data class FlowerEndpointProof(
    val taskId: String,
    val runtimeKey: String,
    val releaseId: String,
    val serverId: String,
    val deviceId: String,
    val requestId: String,
    val artifactSetId: String,
    val manifestSha256: String
)

internal const val UNIFIED_FLOWER_AUDIENCE = "fedops-unified-flower"
private val flowerDnsName = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")

internal fun unifiedFlowerOriginHost(baseUrl: String): String? =
    runCatching { URI(baseUrl) }.getOrNull()?.takeIf {
        it.scheme == "https" && it.port in setOf(-1, 443) && it.rawUserInfo == null
    }?.host?.takeIf {
        it.length <= 253 && flowerDnsName.matches(it) &&
            it.substringAfterLast('.').matches(Regex("[a-z]{2,63}"))
    }

/** The Debug deployment may bind one exact HTTPS API origin to its separately pinned ingress. */
internal fun configuredFixedFlowerHost(baseUrl: String): String? =
    fixedFlowerHost(baseUrl, BuildConfig.FEDOPS_FLOWER_LAB_API_ORIGIN, BuildConfig.FEDOPS_FLOWER_LAB_FIXED_HOST)

internal fun fixedFlowerHost(baseUrl: String, labApiOrigin: String, labFlowerHost: String): String? {
    val api = runCatching { URI(baseUrl) }.getOrNull()
    if (api != null && api.scheme == "https" && api.rawUserInfo == null &&
        api.rawQuery == null && api.rawFragment == null && labApiOrigin.isNotEmpty() &&
        flowerDnsName.matches(labFlowerHost) && "https://${api.rawAuthority}" == labApiOrigin) {
        return labFlowerHost
    }
    return unifiedFlowerOriginHost(baseUrl)
}

private data class FlowerLocation(val address: String, val observedStatus: String)

private fun shortScopeDigest(value: String): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).take(6)
        .joinToString("") { "%02x".format(it) }

/** Exact identity checks and a normal TLS hostname, without accepting IP/URL redirects. */
private fun validateFlowerLocation(
    raw: String, taskId: String, runtimeKey: String, runId: String,
    releaseId: String, artifactSetId: String, fixedHost: String?
): FlowerLocation {
    val root = JSONObject(raw)
    require(root.getString("schemaVersion") == "1.0.0" &&
        root.getString("status") == "READY" &&
        root.getString("purpose") == "endpoint-location-only" &&
        root.getString("authorization") == "REQUIRES_SEPARATE_GATEWAY_JOIN_TOKEN") {
        "FLOWER_DISCOVERY_CONTRACT_INVALID"
    }
    require(root.getString("taskId") == taskId &&
        root.getString("runtimeKey") == runtimeKey &&
        root.getString("campaignRunId") == runId &&
        root.getString("releaseId") == releaseId &&
        root.getString("artifactSetId") == artifactSetId) {
        "FLOWER_DISCOVERY_RUN_SCOPE_MISMATCH"
    }
    val transport = root.getJSONObject("transport")
    val host = transport.getString("host")
    val expectedPrefix = "rt-${shortScopeDigest(runtimeKey)}-${shortScopeDigest(runId)}."
    val suffix = host.removePrefix(expectedPrefix)
    val audience = transport.optString("audience")
    val acceptedHost = if (audience == UNIFIED_FLOWER_AUDIENCE) {
        host == fixedHost
    } else {
        audience.isEmpty() && host.startsWith(expectedPrefix) && flowerDnsName.matches(suffix) &&
            suffix.substringAfterLast('.').length in 2..63
    }
    require(acceptedHost && host.length <= 253 &&
        transport.getString("protocol") == "grpc" &&
        transport.getString("security") == "tls" &&
        transport.getInt("port") == 443 &&
        transport.getString("tlsServerName") == host &&
        transport.getString("purpose") == "endpoint-location-only") {
        "FLOWER_DISCOVERY_TLS_ENDPOINT_INVALID"
    }
    val expiresAt = java.time.Instant.parse(transport.getString("expiresAt")).toEpochMilli()
    val now = System.currentTimeMillis()
    require(expiresAt > now && expiresAt <= now + 10 * 60 * 1000L) {
        "FLOWER_DISCOVERY_ENDPOINT_EXPIRED_OR_UNBOUNDED"
    }
    return FlowerLocation("grpcs://$host:443", "FLOWER_GATEWAY_JOIN_AUTH_PENDING")
}

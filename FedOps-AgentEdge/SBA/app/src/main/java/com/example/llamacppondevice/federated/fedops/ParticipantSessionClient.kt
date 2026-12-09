package com.example.llamacppondevice.federated.fedops

import com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebAuthClient
import com.example.llamacppondevice.federated.web.FedOpsApiException
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Existing Backend capability is telemetry-only. It is never a FIT/execution token. */
data class ParticipantDeviceIdentity(val serverId: String, val deviceId: String)
class ParticipantSessionGrant(val sessionId:String,val clientId:String,val expiresAt:Instant,
    val scope:JSONObject,private val capability:String) {
    fun telemetryBearer():String=capability
    override fun toString()="ParticipantSessionGrant(purpose=python-participant-telemetry, credential=REDACTED)"
}

class ParticipantSessionClient(private val api:FedOpsWebApiClient) {
    private var current:ParticipantSessionGrant?=null
    private var currentMarker:Any?=null
    private var pendingScope:String?=null
    private var runtimeInstanceId:String?=null
    suspend fun join(manifest:FedOpsParticipationManifest,device:ParticipantDeviceIdentity):ParticipantSessionGrant {
        val marker=api.sessionMarker()
        val account=FedOpsWebAuthClient(api).checkSession().userId
        api.requireSession(marker)
        val run=JSONObject(checkNotNull(manifest.campaignIdentityJson){"PARTICIPANT_CAMPAIGN_IDENTITY_MISSING"})
        require(run.getString("contractVersion")=="maincompat-python/1") { "PARTICIPANT_CAMPAIGN_CONTRACT_UNSUPPORTED" }
        require(run.getString("runId")==manifest.campaignRunId && run.getString("releaseId")==manifest.releaseId)
        require(run.getString("status") in setOf("starting","running")) { "ACTIVE_VERIFIED_CAMPAIGN_REQUIRED" }
        val scope=JSONObject().put("serverId",device.serverId).put("accountId",account)
            .put("taskId",manifest.registryTaskId).put("deviceId",device.deviceId).put("clientRuntime","android")
        for(key in listOf("runId","releaseId","modelVersionId","allocationId","checkpointSha256","bundleSha256","parameterSignatureFingerprint")) {
            val value=run.getString(key)
            require(value.isNotBlank()) { "PARTICIPANT_IDENTITY_MISSING: $key" }
            if(key.endsWith("Sha256") || key=="parameterSignatureFingerprint")require(value.matches(Regex("[a-f0-9]{64}")))
            scope.put(key,value)
        }
        scope.put("targetGlobalModelVersion",run.getInt("targetGlobalModelVersion"))
        val identity=scope.toString()
        current?.let { existing->
            if(currentMarker===marker && pendingScope==identity && existing.expiresAt.isAfter(Instant.now().plusSeconds(60)))return existing
        }
        if(currentMarker!==marker || pendingScope!=identity || current!=null) {
            current=null;currentMarker=marker;pendingScope=identity;runtimeInstanceId="android-"+UUID.randomUUID()
        }
        // Keep this instance ID after a lost POST response: Backend upsert is idempotent.
        val request=JSONObject(scope.toString()).put("runtimeInstanceId",checkNotNull(runtimeInstanceId))
        val response=api.postJson("/fedops/api/task-releases/tasks/${manifest.registryTaskId}/participant-sessions",request.toString())
        api.requireSession(marker)
        if(!response.isSuccessful)throw FedOpsApiException(response.code,participantSessionError(response.code,response.body))
        val receipt=JSONObject(response.body)
        require(receipt.getString("schemaVersion")=="1.0.0" && receipt.getString("purpose")=="python-participant-telemetry") { "PARTICIPANT_TOKEN_PURPOSE_MISMATCH" }
        val bound=receipt.getJSONObject("scope")
        for(key in scope.keys())require(bound.get(key)==scope.get(key)) { "PARTICIPANT_SESSION_SCOPE_MISMATCH: $key" }
        require(receipt.getString("runtimeInstanceId")==runtimeInstanceId)
        val expiry=Instant.parse(receipt.getString("expiresAt"));require(expiry.isAfter(Instant.now())) { "PARTICIPANT_SESSION_EXPIRED" }
        val token=receipt.getString("capability")
        require(token.length<=16384 && token.matches(Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}"))) { "PARTICIPANT_CAPABILITY_INVALID" }
        // Consistency checks on an authenticated online receipt, not offline HMAC verification.
        val claims=JSONObject(String(java.util.Base64.getUrlDecoder().decode(token.substringBefore('.')),Charsets.UTF_8))
        require(claims.getString("purpose")=="python-participant-telemetry" && claims.getInt("version")==1)
        require(claims.getString("sessionId")==receipt.getString("sessionId") && claims.getString("clientId")==receipt.getString("clientId") && claims.getString("runtimeInstanceId")==runtimeInstanceId)
        for(key in scope.keys())require(claims.get(key)==scope.get(key)) { "PARTICIPANT_CAPABILITY_SCOPE_MISMATCH: $key" }
        require(kotlin.math.abs(claims.getDouble("expiresAt")*1000-expiry.toEpochMilli())<1.0) { "PARTICIPANT_CAPABILITY_EXPIRY_MISMATCH" }
        require(!receipt.optBoolean("executionAuthorized",false)) { "PARTICIPANT_CAPABILITY_NOT_EXECUTION_AUTHORITY" }
        return ParticipantSessionGrant(receipt.getString("sessionId"),receipt.getString("clientId"),expiry,bound,token).also{current=it}
    }
}

/** Preserve credential-free Backend errors, never echo arbitrary response text. */
internal fun participantSessionError(status:Int,body:String):String {
    val parsed=runCatching{JSONObject(body).optString("code")}.getOrNull()
    val candidate=parsed?.takeIf{it.isNotBlank()} ?: body.trim()
    return candidate.takeIf{it.length<=128 && it.matches(Regex("[A-Z][A-Z0-9_]*(?::[A-Za-z][A-Za-z0-9_]*)?"))}
        ?: when(status){401->"AUTH_SESSION_REQUIRED";403->"PARTICIPANT_ACCESS_DENIED";else->"PARTICIPANT_SESSION_HTTP_$status"}
}

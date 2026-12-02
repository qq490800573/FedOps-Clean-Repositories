package com.example.llamacppondevice.federated.device.status

import android.content.Context
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebAuthClient
import com.example.llamacppondevice.federated.web.FedOpsApiException
import com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Explicit foreground registration/presence; never an FL client registration or certification. */
class DevicePresenceClient internal constructor(private val identityDirectory:File,private val api:FedOpsWebApiClient) {
    constructor(context:Context,api:FedOpsWebApiClient):this(File(context.noBackupFilesDir,"fedops-device"),api)
    suspend fun report(taskId:String,accountId:String,capabilities:DeviceLocalCapabilities,installed:JsonObject?,deviceId:String?):JsonObject {
        require(taskId.matches(Regex("[a-fA-F0-9]{24}")))
        require(deviceId==null || deviceId.matches(Regex("device-[a-f0-9]{64}")))
        val marker=api.sessionMarker()
        check(FedOpsWebAuthClient(api).checkSession().userId==accountId)
        api.requireSession(marker)
        val identity=withContext(Dispatchers.IO){DeviceInstallationIdentity(identityDirectory).getOrCreate()}
        val body=JsonObject().apply {
            addProperty("installationId",identity);addProperty("androidApi",capabilities.androidApi)
            add("abis",JsonArray().apply{capabilities.abis.forEach {add(it)}})
            // Report only library observations; never turn artifact claims into device capabilities.
            add("runtimeCapabilities",JsonArray().apply {capabilityReports(capabilities.ortRuntime).forEach {add(it)}})
            if(installed!=null)add("installedArtifact",JsonObject().apply{
                add("deliveryReleaseId",installed.get("deliveryReleaseId"));add("manifestSha256",installed.get("manifestSha256"))
            })
        }
        val endpoint="/fedops/api/task-releases/tasks/$taskId/devices"+(deviceId?.let{"/$it/presence"}?:"")
        val response=api.postSessionJson(endpoint,body.toString(),marker)
        if(!response.isSuccessful)throw presenceFailure(response,if(deviceId==null)"Device Registration" else "Device Presence")
        api.requireSession(marker)
        check(FedOpsWebAuthClient(api).checkSession().userId==accountId)
        api.requireSession(marker)
        return JsonParser.parseString(response.body).asJsonObject.also {
            validatePresenceIdentity(it, taskId, accountId, identity, deviceId)
        }
    }
    suspend fun lookup(taskId: String, accountId: String, serverId: String? = null): JsonObject? {
        val marker = api.sessionMarker()
        check(FedOpsWebAuthClient(api).checkSession().userId == accountId)
        api.requireSession(marker)
        val identity = withContext(Dispatchers.IO) { DeviceInstallationIdentity(identityDirectory).getOrCreate() }
        val response = api.getSession("/fedops/api/task-releases/tasks/$taskId/devices",marker)
        api.requireSession(marker)
        if (!response.isSuccessful) throw presenceFailure(response,"Device lookup")
        val result = JsonParser.parseString(response.body).asJsonObject
        check((serverId == null || result.get("serverId").asString == serverId) && result.get("taskId").asString == taskId)
        val expected = DeviceInstallationIdentity.deviceId(result.get("serverId").asString, taskId, accountId, identity)
        val global = DeviceInstallationIdentity.globalDeviceId(result.get("serverId").asString,accountId,identity)
        return result.getAsJsonArray("items").map { it.asJsonObject }.firstOrNull {
            (it.get("deviceId").asString == expected || it.get("registrationId")?.asString == global) && it.get("accountId").asString == accountId
        }?.also {
            check(it.get("serverId").asString == result.get("serverId").asString) { "DEVICE_SERVER_SCOPE_MISMATCH" }
            validatePresenceIdentity(it, taskId, accountId, identity, null)
            api.requireSession(marker)
        }
    }
    companion object {
        internal fun capabilityReports(observation:String):List<String> =
            if(Regex("ORT [0-9][^ ]* loaded; execution unverified").matches(observation)) listOf("ort-library-loaded") else emptyList()
    }

}

/** Registration is an identity/presence report; it can never certify or authorize execution. */
internal fun validatePresenceIdentity(row: JsonObject, taskId: String, accountId: String,
    installationId: String, requestedDeviceId: String?) {
    val serverId = row.get("serverId").asString
    require(serverId.isNotBlank()) { "DEVICE_SERVER_SCOPE_MISMATCH" }
    val global = row.get("registrationScope")?.asString == "global-v1"
    val expected = if(global) DeviceInstallationIdentity.globalDeviceId(serverId,accountId,installationId)
        else DeviceInstallationIdentity.deviceId(serverId,taskId,accountId,installationId)
    val actual = if(global) row.get("registrationId").asString else row.get("deviceId").asString
    require(actual == expected && (requestedDeviceId == null || requestedDeviceId == actual)) { "DEVICE_INSTALLATION_SCOPE_MISMATCH" }
    require(row.get("taskId").asString == taskId && row.get("accountId").asString == accountId) { "DEVICE_ACCOUNT_TASK_SCOPE_MISMATCH" }
    require(row.get("registrationStatus").asString == "registered") { "DEVICE_REGISTRATION_INACTIVE" }
    require(row.get("deviceCertification").asString == "not-certified" && !row.get("executionAuthorized").asBoolean) { "REGISTRATION_IS_NOT_EXECUTION_AUTHORITY" }
    if(global) row.addProperty("deviceId",actual)
}

// Preserve stable service errors without exposing arbitrary upstream text or HTML.
internal fun presenceFailure(response: FedOpsWebApiClient.Response, stage: String): FedOpsApiException {
    val code=runCatching {
        JsonParser.parseString(response.body).asJsonObject.get("code")?.asString
    }.getOrNull()?.takeIf {
        it.matches(Regex("(DEVICE|DELIVERY|DOWNLOAD|ARTIFACT|TASK|AUTH|SOURCE|RUNTIME|SESSION|ACCOUNT|SERVER|PARTICIPANT|AUTHENTICATION)_[A-Z0-9_]{1,96}"))
    } ?: "DEVICE_PRESENCE_HTTP_${response.code}"
    return FedOpsApiException(response.code,"$stage HTTP ${response.code} · $code")
}

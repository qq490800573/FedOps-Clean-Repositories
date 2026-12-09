package com.example.llamacppondevice.federated.task

import android.content.Context
import com.example.llamacppondevice.engine.EcgOrtContract
import com.example.llamacppondevice.federated.device.DeviceExecutionClient
import kotlinx.coroutines.CancellationException

/** Local Source integrity plus the live device/account-scoped execution grant. */
class EcgRuntimeCompatibilityValidator(context: Context) {
    private val appContext = context.applicationContext
    suspend fun validate(manifest: FedOpsParticipationManifest): RuntimeCompatibilityResult {
        var installedVerified=false
        var downloadStatus:String?=null
        return try {
            require(manifest.schemaVersion == 1 && manifest.participationStatus.equals("approved", ignoreCase = true))
            val releaseId = requireNotNull(manifest.releaseId)
            val client = DeviceExecutionClient(appContext)
            val installed = client.installedForLocalData(manifest.registryTaskId, releaseId)
            val remote = installed.manifest
            require(remote.get("revision").asInt == manifest.releaseRevision)
            require(remote.get("runtimeKey").asString == manifest.runtimeKey)
            require(remote.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
                .get("parameterSignatureFingerprint").asString == manifest.parameterSignatureFingerprint)
            installedVerified=true
            val access=client.modelAccess(installed)
            downloadStatus=access?.getAsJsonObject("modelAccess")?.get("downloadStatus")?.asString
            val model=remote.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
            if(model.get("architectureId")?.asString in setOf("fedops.declarative-torch-graph:v1", "federated_task.local_training.model:build_model")) {
                // Participation checks the installed runtime. Actual training binds verified local data.
                client.runtimePreflight(installed)
            } else EcgOrtContract.load(installed.directory)
            client.requireExecution(installed)
            RuntimeCompatibilityResult(true, "Ready for Training", installedVerified, downloadStatus)
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) {
            RuntimeCompatibilityResult(false, error.message ?: "Source execution verification failed", installedVerified, downloadStatus)
        }
    }
}

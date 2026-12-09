package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.example.llamacppondevice.federated.device.DeviceModelArtifactRepository
import com.example.llamacppondevice.federated.device.RemoteModelVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun GlobalModelVersions(taskId: String, runtimeKey: String, releaseId: String?) {
    val context = LocalContext.current
    val repository = remember(context) { DeviceModelArtifactRepository(context) }
    val scope = rememberCoroutineScope()
    var versions by remember { mutableStateOf(emptyList<RemoteModelVersion>()) }
    var selected by remember { mutableStateOf<RemoteModelVersion?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }

    TextButton(enabled = !busy, onClick = {
        busy = true
        selected = null
        message = ""
        scope.launch {
            try {
                val history = repository.listModels(runtimeKey)
                require(history.taskId == taskId && history.canDownloadModels) { "Model download unavailable for this task" }
                versions = history.models.filter { it.role == "global" && it.size != null }
                expanded = versions.isNotEmpty()
                if (!expanded) message = "No downloadable global models"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message.orEmpty() }
            finally { busy = false }
        }
    }) { Text("Select aggregated Global Model") }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        versions.forEach { model ->
            DropdownMenuItem(text = { Text("Global V${model.version} · ${model.id}") },
                onClick = { selected = model; expanded = false })
        }
    }
    selected?.let { model ->
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    val artifact = repository.download(taskId, runtimeKey, model)
                    message = "Verified Global V${model.version} · ${artifact.modelVersionId}\nSHA-256 ${artifact.sha256}"
                    val output = com.example.llamacppondevice.federated.device.DeviceExecutionClient(context)
                        .reloadGlobalForProbe(taskId, requireNotNull(releaseId), artifact)
                    message += "\nReloaded · zero-input inference: " + output.take(8).joinToString()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message = e.message.orEmpty() }
                finally { busy = false }
            }
        }) { Text("Download, reload and test Global V${model.version}") }
    }
    if (message.isNotBlank()) Text(message)
}

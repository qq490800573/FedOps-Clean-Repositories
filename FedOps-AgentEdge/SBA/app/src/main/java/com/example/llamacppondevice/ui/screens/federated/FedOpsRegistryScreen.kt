package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.device.PublishedModelCatalog
import com.example.llamacppondevice.federated.web.FedOpsRegistryClient
import com.example.llamacppondevice.federated.web.canRequestRegistryParticipation
import com.example.llamacppondevice.federated.web.registryText
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun FedOpsRegistryScreen(onMyTasks: () -> Unit, modifier: Modifier = Modifier) {
    val client = remember { FedOpsRegistryClient() }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var appliedQuery by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var listing by remember { mutableStateOf<FedOpsRegistryClient.Page?>(null) }
    var detail by remember { mutableStateOf<JsonObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalStateException) {
            error = failure.message?.takeIf { it.startsWith("Registry request") || it.startsWith("Session expired") ||
                it.startsWith("This task") || it.startsWith("Participation request") }
                ?: "Registry unavailable. Refresh or sign in again."
        } catch (_: Exception) {
            error = "Registry unavailable. Check your connection and retry."
        } finally {
            busy = false
        }
    }

    suspend fun load(request: String, index: Int) {
        val result = client.list(request, index)
        listing = result
        appliedQuery = request
        page = index
    }

    LaunchedEffect(client) { perform { load("", 1) } }
    val catalogTask = detail?.registryText("taskId")
    val catalogRelease = detail?.registryText("currentPublishedReleaseId")
    val catalogAllowed = detail?.getAsJsonObject("permissions")?.get("canDownloadModels")?.asBoolean == true
    var androidStatus by remember(catalogTask, catalogRelease, catalogAllowed) { mutableStateOf("Unavailable before model access") }
    LaunchedEffect(catalogTask, catalogRelease, catalogAllowed) {
        if (!catalogAllowed || catalogTask.isNullOrBlank() || catalogRelease.isNullOrBlank()) return@LaunchedEffect
        androidStatus = "Checking Android catalog…"
        try {
            val current = PublishedModelCatalog().list(catalogTask).singleOrNull { it.current && it.releaseId == catalogRelease }
            val artifacts = current?.artifacts.orEmpty()
            androidStatus = if (artifacts.isEmpty()) current?.availability ?: "Current Android artifact unavailable"
            else artifacts.joinToString { "${it.artifactSetId} · inference files ${it.inferenceFilesPresent} · training files ${it.trainingFilesPresent}" }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            androidStatus = "Android catalog unavailable"
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Task Registry")
        TextButton(onClick = onMyTasks, enabled = !busy) { Text("My Tasks") }
        error?.let { Text(it) }
        if (busy) Text("Loading…")
        val selected = detail
        if (selected == null) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Search by task, owner or tag") }, singleLine = true)
            Button(onClick = { scope.launch { perform { load(query.trim(), 1) } } }, enabled = !busy) { Text("Search") }
            if (!busy && listing?.tasks?.isEmpty() == true) Text("No matching tasks.")
            listing?.tasks.orEmpty().forEach { task ->
                TextButton(onClick = { scope.launch { perform { detail = client.detail(task) } } }, enabled = !busy) {
                    Text("${task.registryText("title")} · ${task.getAsJsonObject("owner").registryText("handle")}")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { scope.launch { perform { load(appliedQuery, page - 1) } } }, enabled = !busy && page > 1) { Text("Previous") }
                TextButton(onClick = { scope.launch { perform { load(appliedQuery, page + 1) } } }, enabled = !busy && page < (listing?.lastPage ?: 0)) { Text("Next") }
            }
        } else {
            TextButton(onClick = { detail = null; error = null }, enabled = !busy) { Text("Back to Registry") }
            Text(selected.registryText("title"))
            Text("Owner · ${selected.getAsJsonObject("owner").registryText("handle")}")
            Text(selected.registryText("description").ifBlank { selected.registryText("summary") })
            val properties = listOf("visibility" to "Visibility", "participationPolicy" to "Policy",
                "currentPublishedReleaseId" to "Published Release", "modelType" to "Model type",
                "dataType" to "Data requirement")
            properties.forEach { (field, title) -> Text("$title · ${selected.registryText(field).ifBlank { "Unavailable" }}") }
            val permissions = selected.getAsJsonObject("permissions")
            val participation = if (permissions.get("isOwner")?.asBoolean == true) "Owner"
                else permissions.registryText("participationStatus").ifBlank { "Not requested" }
            Text("Participation · $participation")
            Text("Android artifacts · $androidStatus")
            Text("Android delivery, runtime certification and Campaign eligibility are checked separately in Device Model and Training.")
            Button(onClick = { scope.launch { perform { detail = client.detail(selected) } } }, enabled = !busy) { Text("Refresh status") }
            if (selected.canRequestRegistryParticipation()) {
                Button(onClick = { scope.launch { perform { detail = client.requestParticipation(selected) } } }, enabled = !busy) {
                    Text("Request FL Participation")
                }
            }
        }
    }
}

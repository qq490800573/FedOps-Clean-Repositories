package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.device.status.DeviceConnectionState
import com.example.llamacppondevice.federated.device.status.DeviceStatusState
import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities
import java.time.Instant

@Composable
fun DeviceStatusCard(status: DeviceStatusState, capabilities: DeviceLocalCapabilities, onRefresh: () -> Unit) {
    FedOpsCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Device Status", style = MaterialTheme.typography.titleMedium)
            Text("Connected Server: ${status.scope?.server?.displayName ?: "No active account session"}")
            status.scope?.server?.canonicalBaseUrl?.let { Text(it) }
            Text("Connection: ${status.connection}")
            Text("Authentication Status: ${if (status.authenticated) "Authenticated (last verified session)" else "Not authenticated"}")
            Text(if (status.authenticated) "Authenticated connection observation. Use Device Models to query or register server device status." else status.message)
            Text("Device Identity: ${capabilities.identityMessage}")
            Text("Device Registration: server-confirmed Task status is shown in Device Models.")
            Text("Signing in registers this installation for your owned Tasks. Register / Report presence retries the authenticated Task operation.")
            Text("Last Seen: query the server registration result in Device Models; Auth Check is not presence.")
            Text("Last communication: ${status.lastCommunicationAt?.let { Instant.ofEpochMilli(it).toString() } ?: "Not checked"} (local observation of Auth Check)")
            Text("Runtime Capabilities", style = MaterialTheme.typography.titleSmall)
            Text("Android API Level: ${capabilities.androidApi}")
            Text("ABI: ${capabilities.abis.joinToString()}")
            Text(capabilities.ortRuntime)
            Text("Inference: ${capabilities.inference}")
            Text("Training: ${capabilities.training}")
            Text("Device certification and execution grant: current Task API results below.")
            Text("Release and installation: current Published manifest and verified local files below.")
            Button(onClick = onRefresh, enabled = status.scope != null && status.connection != DeviceConnectionState.Connecting) {
                Text("Refresh connection and Task device status")
            }
        }
    }
}

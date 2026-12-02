package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.web.*
import com.example.llamacppondevice.ui.components.*

@Composable
fun FedOpsLoginScreen(
    loading: Boolean,
    errorMessage: String?,
    onLogin: (String, String) -> Unit,
    servers: List<FedOpsServerProfile>,
    selected: FedOpsServerProfile,
    onSelectServer: (String) -> Unit,
    onSaveServer: (String, String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var username by remember { mutableStateOf("") }
    var password by remember(selected) { mutableStateOf("") }
    var url by remember(selected) { mutableStateOf(selected.canonicalBaseUrl) }
    var expanded by remember { mutableStateOf(false) }
    var adding by remember(selected) { mutableStateOf(false) }
    var serverName by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    val ready = !loading && !adding && selected.canonicalBaseUrl.isNotBlank() && url == selected.canonicalBaseUrl
    fun submit() {
        if (ready && username.isNotBlank() && password.isNotBlank()) {
            onLogin(username.trim(), password)
            password = ""
        }
    }
    FedOpsPage(modifier = modifier, scrollable = true) {
        FedOpsBrand(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 8.dp), title = "FedOps OnDevice")
        FedOpsCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Sign in to access your federated learning tasks.", style = MaterialTheme.typography.bodyMedium)
                Text("FedOps server")
                Box {
                    OutlinedButton(onClick = { expanded = true }, enabled = !loading) { Text(selected.displayName) }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        servers.forEach { server ->
                            DropdownMenuItem(text = { Text(server.displayName) }, onClick = {
                                password = ""
                                expanded = false
                                onSelectServer(server.serverId)
                            })
                        }
                    }
                }
                OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Server URL") },
                    placeholder = { Text("https://server.example/fedops") }, singleLine = true,
                    readOnly = selected.environment in setOf(ServerEnvironment.MAIN, ServerEnvironment.DEBUG_USB),
                    enabled = !loading, modifier = Modifier.fillMaxWidth())
                if (selected.environment in setOf(ServerEnvironment.LOCAL, ServerEnvironment.CUSTOM) && url != selected.canonicalBaseUrl) {
                    TextButton(onClick = { onSaveServer(selected.displayName, url, false) }, enabled = !loading && url.isNotBlank()) { Text("Save server URL") }
                }
                if (url.startsWith("http://")) {
                    Text("Unencrypted HTTP. Trusted local test networks only.", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { adding = !adding }, enabled = !loading) { Text(if (adding) "Cancel" else "Add server") }
                if (adding) {
                    OutlinedTextField(value = serverName, onValueChange = { serverName = it }, label = { Text("Server name") }, singleLine = true)
                    OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Server URL") }, singleLine = true)
                    TextButton(onClick = { onSaveServer(serverName, customUrl, true) },
                        enabled = !loading && serverName.isNotBlank() && customUrl.isNotBlank()) { Text("Save server") }
                }
                OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("FedOps ID") },
                    enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Password") },
                    enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                errorMessage?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = if (it.startsWith("Connected.")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                FedOpsButton(onClick = { submit() }, enabled = ready && username.isNotBlank() && password.isNotBlank()) {
                    Text(if (loading) "Connecting" else "Sign in with FedOps")
                }
            }
        }
    }
}

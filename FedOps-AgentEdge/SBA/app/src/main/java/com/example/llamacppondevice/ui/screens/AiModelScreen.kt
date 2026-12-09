package com.example.llamacppondevice.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.federated.inference.EcgAgentRegistry
import com.example.llamacppondevice.federated.inference.EcgAgentTool
import com.example.llamacppondevice.federated.inference.EcgDynamicOrtRuntime
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

private data class CachedEcgModel(
    val versionId: String,
    val sourceFormat: String,
    val sourceFile: File,
    val sourceSha256: String,
    val size: Long,
    val taskId: String
)

/** Existing MainActivity call signature is intentionally retained. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiModelScreen(
    onNavigateBack: () -> Unit,
    onPredictSteps: (FloatArray, Int, Int) -> Unit,
    onPredictWeight: (FloatArray, FloatArray, FloatArray) -> Unit,
    stepsPredictionResult: Float?,
    weightPredictionResult: Float?,
    ecgDatasetUri: String? = null
) {
    val context = LocalContext.current.applicationContext
    val tool = remember { EcgAgentTool(context) }
    val scope = rememberCoroutineScope()
    var boundId by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var agentStatus by remember { mutableStateOf("Not built") }
    var agentResult by remember { mutableStateOf<String?>(null) }
    DisposableEffect(tool) { onDispose { tool.close() } }
    var refreshKey by remember { mutableIntStateOf(0) }
    var cachedModels by remember { mutableStateOf<List<CachedEcgModel>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(refreshKey) {
        loading = true
        loadError = null
        try {
            cachedModels = withContext(Dispatchers.IO) {
                loadCachedEcgModels(context.filesDir)
            }
            if (cachedModels.none { it.versionId == selectedId }) {
                selectedId = cachedModels.firstOrNull()?.versionId
            }
        } catch (e: Exception) {
            loadError = e.message ?: "Unable to inspect local artifacts"
            cachedModels = emptyList()
            selectedId = null
        } finally {
            loading = false
        }
    }

    val selected = cachedModels.firstOrNull { it.versionId == selectedId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ECG Agent") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "뒤로 가기")
                    }
                }
            )
        }
    ) { insets ->
        FedOpsPage(modifier = Modifier.padding(insets), scrollable = true) {
            Text("Local ECG Agent", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Select a previously downloaded FedOps ECG model. " +
                    "An original PyTorch model is not an executable Android ONNX artifact.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Historical model", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { refreshKey++ }) { Text("Refresh local models") }
                    if (loading) Text("Checking local model cache...")
                    if (loadError != null) {
                        Text(loadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                    }
                    if (!loading && cachedModels.isEmpty()) {
                        Text("No verified cached ECG models found. Download a model from Device Model first.")
                    }
                    cachedModels.forEach { model ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = selectedId == model.versionId,
                                onClick = { selectedId = model.versionId }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Model ID: ${model.versionId.take(12)}…")
                                Text(
                                    "${model.sourceFormat.uppercase()} · ${model.size} bytes",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Model & runtime", style = MaterialTheme.typography.titleMedium)
                    Text("Selected version ID: ${selected?.versionId ?: "None"}")
                    Text("Original artifact: ${if (selected != null) "Verified ${selected.sourceFormat}" else "Unavailable"}")
                    Text("Android inference artifact: ${if (boundId == selected?.versionId) "Bound / verified" else "Not bound"}")
                    Text("Runtime: ${if (boundId == selected?.versionId) "Dynamic ONNX · 15 inputs" else "ONNX Runtime (pending model binding)"}")
                    Text("ECG data provider: ${if (ecgDatasetUri.isNullOrBlank()) "Not prepared" else "Prepared dataset available"}")
                    if (selected != null) {
                        Text(
                            "Source SHA-256: ${selected.sourceSha256.take(20)}…",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Device Agent", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Building requires an ONNX artifact provably derived from the " +
                            "selected historical model, a validated input contract, " +
                            "and a connected local ECG data provider."
                    )
                    val supported = selected != null &&
                        selected.taskId == EcgDynamicOrtRuntime.TASK_ID &&
                        selected.sourceFormat == "pth" &&
                        selected.sourceSha256.equals(EcgDynamicOrtRuntime.SOURCE_SHA, ignoreCase = true)
                    Button(
                        onClick = {
                            val target = selected ?: return@Button
                            scope.launch {
                                working = true
                                boundId = null
                                agentResult = null
                                agentStatus = "Loading 15-input Dynamic ONNX..."
                                try {
                                    withContext(Dispatchers.IO) {
                                        tool.bind(target.sourceFile, target.versionId)
                                        EcgAgentRegistry(context).activate(target.sourceFile, target.versionId)
                                    }
                                    boundId = target.versionId
                                    agentStatus = "Bound model version: ${target.versionId} · SHA-256: ${target.sourceSha256.take(16)}… · 14 tensors"
                                } catch (e: Exception) {
                                    agentStatus = "Build failed: ${e.message}"
                                } finally { working = false }
                            }
                        },
                        enabled = supported && !working,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Build ECG Agent") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                working = true
                                try {
                                    // Smoke only. Replace with HealthCollector 256-sample MLII heartbeat provider.
                                    val smoke = FloatArray(256) { i ->
                                        kotlin.math.sin(i.toDouble() * 0.055).toFloat()
                                    }
                                    val result = withContext(Dispatchers.Default) { tool.invoke(smoke) }
                                    agentResult = "Synthetic ECG smoke: ${result.className} · " +
                                        "logits=${result.logits.joinToString(prefix = "[", postfix = "]") { "%.4f".format(it) }} · " +
                                        "%.1f ms".format(result.inferenceMs)
                                } catch (e: Exception) { agentResult = "Inference failed: ${e.message}" }
                                finally { working = false }
                            }
                        },
                        enabled = boundId == selected?.versionId && !working,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Run synthetic ECG smoke test") }
                    OutlinedButton(
                        onClick = {
                            val uri = ecgDatasetUri ?: return@OutlinedButton
                            scope.launch {
                                working = true
                                agentResult = "Reading HealthCollector ECG sample..."
                                try {
                                    val inference = withContext(Dispatchers.IO) {
                                        tool.invokePreparedDataset(uri, 0)
                                    }
                                    val result = inference.result
                                    agentResult = "HealthCollector ECG sample ${inference.sampleIndex + 1}/${inference.totalSamples}: " +
                                        "predicted=${result.className} · " +
                                        "logits=${result.logits.joinToString(prefix = "[", postfix = "]") { "%.4f".format(it) }} · " +
                                        "%.1f ms".format(result.inferenceMs)
                                } catch (e: Exception) {
                                    agentResult = "HealthCollector inference failed: ${e.message}"
                                } finally { working = false }
                            }
                        },
                        enabled = boundId == selected?.versionId && !working && !ecgDatasetUri.isNullOrBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Run HealthCollector ECG") }
                    if (ecgDatasetUri.isNullOrBlank()) {
                        Text("Prepare ECG Dataset in Local Data, then return to ECG Agent.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Text(agentStatus, style = MaterialTheme.typography.bodySmall)
                    agentResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (!supported) Text(
                        "No matching device weight pack for the selected model SHA-256. This build supports any verified ECG model whose SHA-256 equals the bundled Global v26 weights.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "HealthCollector inference reads one prepared ECG heartbeat; this does not switch the " +
                            "existing 14-tensor ECG FL training backend to ORT Training.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(112.dp))
        }
    }
}

/** Reads only metadata and files under the app's existing model-artifacts cache. */
private fun loadCachedEcgModels(filesDir: File): List<CachedEcgModel> {
    val root = File(filesDir, "fedops/model-artifacts")
    if (!root.isDirectory) return emptyList()
    val ecgTaskId = "6aae906fb474d432947ad45e"
    val taskRoot = File(root, ecgTaskId)
    if (!taskRoot.isDirectory) return emptyList()
    val result = mutableListOf<CachedEcgModel>()
    taskRoot.listFiles()?.filter { it.isDirectory }?.forEach { versionDir ->
        versionDir.listFiles()?.filter { it.isDirectory }?.forEach checksumLoop@ { checksumDir ->
            val metadataFile = File(checksumDir, "metadata.json")
            if (!metadataFile.isFile) return@checksumLoop
            try {
                val metadata = JSONObject(metadataFile.readText())
                val versionId = metadata.optString("modelVersionId", versionDir.name)
                val format = metadata.optString("format", "pth").lowercase()
                val checksum = metadata.optString("checksum", checksumDir.name).lowercase()
                if (!Regex("[0-9a-f]{24}").matches(versionId) ||
                    !Regex("[0-9a-f]{64}").matches(checksum) ||
                    format !in setOf("pth", "safetensors")) return@checksumLoop
                val file = File(checksumDir, "model.$format")
                if (!file.isFile || file.length() == 0L) return@checksumLoop
                if (sha256(file) != checksum) return@checksumLoop
                result.add(CachedEcgModel(versionId, format, file, checksum, file.length(), ecgTaskId))
            } catch (_: Exception) {
                // Invalid or partially written metadata must not be shown as verified.
            }
        }
    }
    return result.sortedByDescending { it.sourceFile.lastModified() }.distinctBy { it.versionId }
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

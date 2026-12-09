package com.example.llamacppondevice.deviceagent

import android.content.Context
import com.example.llamacppondevice.federated.inference.EcgAgentRegistry
import com.example.llamacppondevice.federated.inference.EcgAgentTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

/** Task-independent contract: new agents are registered as adapters, not chat-screen branches. */
data class DeviceAgentDescriptor(
    val id: String,
    val displayName: String,
    val taskId: String,
    val modelVersionId: String,
    val operations: List<String>
)

data class DeviceAgentRequest(
    val agentId: String,
    val operationId: String,
    val datasetUri: String? = null,
    val sampleIndex: Int = 0
)

data class DeviceAgentResponse(val text: String)

interface DeviceAgentAdapter : Closeable {
    fun discover(): DeviceAgentDescriptor?
    suspend fun invoke(request: DeviceAgentRequest): DeviceAgentResponse
}

/** Local registry of installed adapter implementations; no task conditionals in chat UI. */
class DeviceAgentGateway(context: Context) : Closeable {
    private val adapters: List<DeviceAgentAdapter> = listOf(EcgDeviceAgentAdapter(context.applicationContext))
    fun listAgents(): List<DeviceAgentDescriptor> = adapters.mapNotNull { it.discover() }
    suspend fun invoke(request: DeviceAgentRequest): DeviceAgentResponse {
        val adapter = adapters.firstOrNull { it.discover()?.id == request.agentId }
            ?: error("Agent not ready. Build and validate it in AI Model first.")
        val descriptor = requireNotNull(adapter.discover())
        require(request.operationId in descriptor.operations) { "Unsupported operation: ${request.operationId}" }
        return adapter.invoke(request)
    }
    override fun close() = adapters.forEach { it.close() }
}

/** Compatibility adapter for verified ECG v1; the gateway is independent of ECG. */
private class EcgDeviceAgentAdapter(context: Context) : DeviceAgentAdapter {
    private val registry = EcgAgentRegistry(context)
    private val tool = EcgAgentTool(context)
    private var boundVersion: String? = null
    private val lock = Any()

    override fun discover(): DeviceAgentDescriptor? {
        val binding = registry.active() ?: return null
        return DeviceAgentDescriptor(
            id = "fedops.ecg.classification",
            displayName = "ECG Classification Agent",
            taskId = "6aae906fb474d432947ad45e",
            modelVersionId = binding.versionId,
            operations = listOf("status", "predict")
        )
    }

    override suspend fun invoke(request: DeviceAgentRequest): DeviceAgentResponse = withContext(Dispatchers.IO) {
        val binding = registry.active() ?: error("ECG Agent is not built")
        if (request.operationId == "status") {
            return@withContext DeviceAgentResponse("ECG Agent ready\nVersion: ${binding.versionId}\nSHA-256: ${binding.sourceSha256}")
        }
        val uri = request.datasetUri?.takeIf { it.isNotBlank() }
            ?: error("Prepare ECG Dataset in Local Data first")
        synchronized(lock) {
            if (boundVersion != binding.versionId) {
                tool.bind(binding.sourceFile, binding.versionId)
                boundVersion = binding.versionId
            }
        }
        // Serialized inference: the underlying ONNX session and mutable input buffers belong to this adapter.
        val prediction = synchronized(lock) {
            kotlinx.coroutines.runBlocking { tool.invokePreparedDataset(uri, request.sampleIndex) }
        }
        val result = prediction.result
        DeviceAgentResponse(
            "${prediction.sampleIndex + 1}/${prediction.totalSamples} ECG\n" +
                "Prediction: ${result.className}\n" +
                "Probabilities: ${result.probabilities.joinToString(prefix = "[", postfix = "]") { "%.4f".format(java.util.Locale.US, it) }}\n" +
                "Logits: ${result.logits.joinToString(prefix = "[", postfix = "]") { "%.4f".format(java.util.Locale.US, it) }}\n" +
                "Model: ${binding.versionId}\nInference: ${"%.2f".format(java.util.Locale.US, result.inferenceMs)} ms\n" +
                "Research inference only; not a medical diagnosis."
        )
    }
    override fun close() = synchronized(lock) { tool.close(); boundVersion = null }
}

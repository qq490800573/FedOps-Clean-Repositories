package com.example.llamacppondevice.federated.inference

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.OnnxJavaType
import com.google.gson.JsonObject
import com.example.llamacppondevice.federated.device.PublishedDeviceReleaseRepository
import com.example.llamacppondevice.federated.device.SourceDeliveryScope
import com.example.llamacppondevice.federated.device.SourceDeliveryManifest
import com.example.llamacppondevice.federated.device.SourceDeliveryInstaller
import java.io.File
import java.nio.FloatBuffer

/** Already-preprocessed model inputs and explicit global parameters, keyed by graph input name. */
data class DeviceFloatInput(val shape: LongArray, val values: FloatArray)

interface DeviceInferenceRuntime : AutoCloseable {
    fun validateContract(inputs:Set<String>,output:String) {error("INFERENCE_METADATA_UNAVAILABLE")}
    fun predict(inputs: Map<String, DeviceFloatInput>): Map<String, FloatArray>
}

/** Registry dispatch never infers full-training support from ORT library availability. */
class DeviceInferenceRuntimeRegistry {
    fun open(installedRoot: File, manifest: JsonObject, sourceScope: SourceDeliveryScope? = null): DeviceInferenceRuntime {
        val sourceBound = manifest.get("schemaVersion")?.asString == "2.0.0"
        if (sourceBound) {
            SourceDeliveryManifest.validateInstalled(manifest, requireNotNull(sourceScope) { "INFERENCE_SOURCE_SCOPE_REQUIRED" })
            SourceDeliveryInstaller.verify(installedRoot, manifest)
            SourceDeliveryManifest.validateRuntime(manifest, com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI, OrtEnvironment.getEnvironment().version)
        } else PublishedDeviceReleaseRepository.verifyInstalled(installedRoot, manifest)
        val path = inferenceArtifactPath(manifest)
        val model = File(installedRoot, path).canonicalFile
        require(model.toPath().startsWith(installedRoot.canonicalFile.toPath()) && model.isFile)
        return ExplicitParameterOrtInference(model)
    }
}

private class ExplicitParameterOrtInference(model: File) : DeviceInferenceRuntime {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { environment.createSession(model.absolutePath, it) }
    override fun validateContract(inputs:Set<String>,output:String) {
        require(session.inputNames==inputs && output in session.outputNames){"INFERENCE_TENSOR_MAPPING_MISMATCH"}
        require(session.inputInfo.values.all{(it.info as? TensorInfo)?.type==OnnxJavaType.FLOAT} &&
            (session.outputInfo.getValue(output).info as? TensorInfo)?.type==OnnxJavaType.FLOAT){"INFERENCE_TENSOR_DTYPE_MISMATCH"}
    }
    @Synchronized override fun predict(inputs: Map<String, DeviceFloatInput>): Map<String, FloatArray> {
        require(inputs.keys == session.inputNames) { "Model input/parameter names mismatch" }
        val tensors = mutableMapOf<String, OnnxTensor>()
        try {
            for ((name, input) in inputs) {
                val info = session.inputInfo.getValue(name).info as? TensorInfo ?: error("Non-tensor model input")
                require(info.type == OnnxJavaType.FLOAT && input.shape.size == info.shape.size)
                var count = 1L
                input.shape.forEachIndexed { index, dimension ->
                    require(dimension > 0 && (info.shape[index] < 0 || dimension == info.shape[index])) { "Model input shape mismatch: $name" }
                    count = Math.multiplyExact(count, dimension)
                }
                require(count == input.values.size.toLong() && input.values.all { it.isFinite() })
                tensors[name] = OnnxTensor.createTensor(environment, FloatBuffer.wrap(input.values), input.shape)
            }
            return session.run(tensors).use { result ->
                session.outputNames.associateWith { name ->
                    val output = result.get(name).orElseThrow { IllegalStateException("Missing model output") } as? OnnxTensor
                        ?: error("Non-tensor output")
                    require((output.info as TensorInfo).type == OnnxJavaType.FLOAT)
                    val buffer = output.floatBuffer
                    FloatArray(buffer.remaining()).also { buffer.get(it); require(it.all { value -> value.isFinite() }) }
                }
            }
        } finally { tensors.values.forEach { it.close() } }
    }
    @Synchronized override fun close() = session.close()
}

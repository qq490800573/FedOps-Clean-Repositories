package com.example.llamacppondevice.federated.inference

import com.example.llamacppondevice.federated.device.PublishedDeviceReleaseRepository
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/** Installed Published weights for inference; supplied global parameters always override that pack. */
class InstalledExplicitInference(root: File, manifest: JsonObject, sourceScope: com.example.llamacppondevice.federated.device.SourceDeliveryScope? = null) : AutoCloseable {
    private val mapping: JsonObject
    private val bridge: ExplicitParameterInputs
    private val publishedParameters: Map<String, DeviceFloatInput>
    private val runtime: DeviceInferenceRuntime
    init {
        if (manifest.get("schemaVersion")?.asString == "2.0.0") {
            com.example.llamacppondevice.federated.device.SourceDeliveryManifest.validateInstalled(manifest, requireNotNull(sourceScope) { "INFERENCE_SOURCE_SCOPE_REQUIRED" })
            com.example.llamacppondevice.federated.device.SourceDeliveryInstaller.verify(root, manifest)
        } else PublishedDeviceReleaseRepository.verifyInstalled(root, manifest)
        val files = manifest.getAsJsonArray("downloads").map { it.asJsonObject }
        val mappings = files.filter { it.get("role").asString in setOf("contract", "parameter-mapping") && it.get("path").asString.endsWith(".json") }
            .mapNotNull { file ->
                val mapping = JsonParser.parseString(File(root, file.get("path").asString).readText()).asJsonObject
                val sourceMapping = manifest.get("schemaVersion")?.asString == "2.0.0" &&
                    file.get("role").asString == "parameter-mapping" && isSourceInferenceMapping(mapping)
                mapping.takeIf { sourceMapping || it.get("mode")?.asString == "explicit-parameter-inputs" }
            }
        require(mappings.size == 1) { "Exactly one explicit parameter mapping required" }
        mapping = mappings.single()
        val fingerprint = manifest.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract").get("parameterSignatureFingerprint").asString
        bridge = ExplicitParameterInputs(mapping, fingerprint)
        bridge.validateModelContract(manifest.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract"))
        val archives = files.filter { it.get("role").asString in setOf("parameters", "initial-parameters") && it.get("path").asString.endsWith(".npz") }
        require(archives.size == 1) { "Exactly one declared parameter archive required" }
        publishedParameters = bridge.fromArchive(File(root, archives.single().get("path").asString))
        runtime = DeviceInferenceRuntimeRegistry().open(root, manifest, sourceScope)
        try{runtime.validateContract(publishedParameters.keys+mapping.get("modelInput").asString,mapping.get("modelOutput").asString)}catch(error:Throwable){runtime.close();throw error}
    }
    fun predict(preprocessed: DeviceFloatInput, globalParameters: FlowerParameters? = null): FloatArray {
        val inputs = if (globalParameters == null) publishedParameters else bridge.fromGlobalParameters(globalParameters)
        val output = runtime.predict(inputs + (mapping.get("modelInput").asString to preprocessed))
        return requireNotNull(output[mapping.get("modelOutput").asString]) { "Declared model output missing" }
    }
    override fun close() = runtime.close()
}

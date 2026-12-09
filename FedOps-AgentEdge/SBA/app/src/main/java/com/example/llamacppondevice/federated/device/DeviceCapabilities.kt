package com.example.llamacppondevice.federated.device

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Empty until a provider's model, preprocessing and training contracts have local implementations. */
object DeviceCapabilities {
    fun declaration(providers: List<LocalRuntimeCapability> = emptyList()): JsonObject = JsonObject().apply {
        addProperty("schemaVersion", "1.0.0")
        addProperty("platform", "android")
        add("supportedContracts", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("name", "fedops.device-bundle")
                addProperty("major", 1)
                addProperty("minMinor", 0)
                addProperty("maxMinor", 0)
            })
        })
        // Loading an inference graph alone does not prove DataProvider/preprocessing or full-training support.
        require(providers.map { it.id }.toSet().size == providers.size) { "Duplicate local Runtime registration" }
        add("runtimeProviders", JsonArray().apply { providers.forEach { add(it.toJson()) } })
    }
}

/** Values belong to locally implemented/probed adapters; never construct by echoing a remote Manifest. */
data class LocalRuntimeCapability(
    val id: String,
    val version: String,
    val capabilities: Set<String>,
    val modelArchitectureIds: Set<String>,
    val parameterSignatureFingerprints: Set<String>,
    val dataContractFingerprints: Set<String>,
    val trainingContractFingerprints: Set<String>
) {
    init {
        require(id.isNotBlank() && Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?").matches(version)) { "A concrete Runtime version is required" }
        if (id == "android-onnx-explicit-parameter-inference") {
            require(capabilities.all { it in setOf("local-inference", "explicit-parameter-inputs") }) { "Inference provider cannot declare training" }
        }
        require(capabilities.isNotEmpty() && capabilities.none { it.isBlank() })
        require(modelArchitectureIds.isNotEmpty() && modelArchitectureIds.none { it.isBlank() })
        for (group in listOf(parameterSignatureFingerprints, dataContractFingerprints, trainingContractFingerprints)) {
            require(group.isNotEmpty() && group.all { Regex("[a-f0-9]{64}").matches(it) }) { "Local contract fingerprints required" }
        }
    }
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("id", id)
        addProperty("version", version)
        for ((name, values) in listOf("capabilities" to capabilities, "modelArchitectureIds" to modelArchitectureIds,
            "parameterSignatureFingerprints" to parameterSignatureFingerprints, "dataContractFingerprints" to dataContractFingerprints,
            "trainingContractFingerprints" to trainingContractFingerprints)) {
            add(name, JsonArray().apply { values.sorted().forEach { add(it) } })
        }
    }
}

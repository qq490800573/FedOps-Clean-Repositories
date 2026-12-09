package com.example.llamacppondevice.federated.inference

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.example.llamacppondevice.federated.device.DeviceParameterContract

internal fun isSourceInferenceMapping(mapping: JsonObject): Boolean =
    mapping.get("schemaVersion")?.asString == "1.0.0" && !mapping.has("mode") &&
        mapping.has("parameterSignatureFingerprint") && mapping.has("modelInput") && mapping.has("modelOutput") &&
        mapping.getAsJsonArray("parameters")?.let { rows ->
            rows.size() > 0 && rows.all { it.isJsonObject && it.asJsonObject.has("onnxInput") && it.asJsonObject.has("pytorchName") }
        } == true

/** Wire-order bridge for inference, not a local optimizer or training capability. */
class ExplicitParameterInputs(mapping: JsonObject, private val expectedFingerprint: String) {
    private data class Spec(val name: String, val input: String, val shape: LongArray)
    private val specs: List<Spec>
    private val contract: DeviceParameterContract
    init {
        require(isSourceInferenceMapping(mapping) || (mapping.get("schemaVersion")?.asString == "3" && mapping.get("mode")?.asString == "explicit-parameter-inputs"))
        require(expectedFingerprint.matches(Regex("[a-f0-9]{64}")) && mapping.get("parameterSignatureFingerprint").asString == expectedFingerprint)
        specs = mapping.getAsJsonArray("parameters").mapIndexed { index, value ->
            val row = value.asJsonObject
            require(row.get("index").asInt == index && row.get("dtype").asString == "float32")
            val shape = row.getAsJsonArray("shape").map { it.asBigDecimal.longValueExact() }.toLongArray()
            require(shape.all { it > 0 })
            Spec(row.get("pytorchName").asString, row.get("onnxInput").asString, shape)
        }
        require(specs.isNotEmpty() && specs.map { it.name }.toSet().size == specs.size && specs.map { it.input }.toSet().size == specs.size)
        require(specs.none { it.name.isBlank() || it.input.isBlank() || it.input == mapping.get("modelInput").asString })
        val description = JsonObject().apply {
            addProperty("parameterSignatureFingerprint", expectedFingerprint)
            add("parameters", JsonArray().apply { specs.forEach { spec ->
                add(JsonObject().apply {
                    addProperty("name", spec.name); addProperty("dtype", "float32")
                    add("shape", JsonArray().apply { spec.shape.forEach { add(it) } })
                })
            } })
        }
        contract = DeviceParameterContract.fromModelContract(description)
    }
    fun validateModelContract(contract: JsonObject) {
        require(contract.get("parameterSignatureFingerprint").asString == expectedFingerprint)
        val candidate = DeviceParameterContract.fromModelContract(contract)
        require(candidate.layout.size == specs.size) { "Model contract parameter count mismatch" }
        specs.forEachIndexed { index, spec ->
            val row = candidate.layout[index]
            require(row.name == spec.name && row.shape.map { it.toLong() }.toLongArray().contentEquals(spec.shape)) { "Model contract parameter signature mismatch" }
        }
    }

    fun fromArchive(file: java.io.File): Map<String, DeviceFloatInput> =
        NpzParameterArchive.read(file, specs.associate { it.input to it.shape.copyOf() })

    fun fromGlobalParameters(parameters: FlowerParameters): Map<String, DeviceFloatInput> {
        contract.validate(parameters)
        return specs.mapIndexed { index, spec ->
            val tensor = parameters.tensors[index]
            spec.input to DeviceFloatInput(spec.shape.copyOf(), tensor.values.copyOf())
        }.toMap()
    }
}

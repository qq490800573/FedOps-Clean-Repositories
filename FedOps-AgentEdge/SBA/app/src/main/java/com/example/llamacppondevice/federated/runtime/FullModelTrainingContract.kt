package com.example.llamacppondevice.federated.runtime

import com.example.llamacppondevice.federated.device.DeviceParameterContract
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Pre-execution guard shared with inference parameter validation; not a training backend or device attestation. */
class FullModelTrainingContract(model: JsonObject, training: JsonObject) {
    private val parameters = DeviceParameterContract.fromModelContract(model)
    val optimizerStatePolicy: String = training.get("optimizerStatePolicy")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        ?: throw IllegalArgumentException("Explicit optimizer state policy required")
    init {
        require(optimizerStatePolicy in setOf("reset-each-fit", "persist-per-client")) { "Explicit optimizer state policy required" }
        require(training.get("parameterScope")?.isJsonObject == true) { "Complete parameter scope required" }
        val scope = training.getAsJsonObject("parameterScope")
        require(scope.keySet() == setOf("mode", "trainableParameters") && scope.get("mode").asString == "full-model")
        require(scope.get("trainableParameters")?.isJsonArray == true)
        val names = scope.getAsJsonArray("trainableParameters").map {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString
        }
        require(names == parameters.layout.map { it.name }) { "Complete ordered trainable parameter scope required" }
    }
    val parameterLayout: List<FlowerTensorLayout>
        get() = parameters.layout.map { FlowerTensorLayout(it.name, it.shape.copyOf()) }
    fun validateFitIns(globalParameters: FlowerParameters) = parameters.validate(globalParameters)
    fun validateFitRes(updatedParameters: FlowerParameters) = parameters.validate(updatedParameters)

    /** A backend cannot silently reset state when the reviewed contract requires persistence. */
    fun executionPolicy(backendOptimizerStatePolicy: String): JsonObject {
        require(backendOptimizerStatePolicy == optimizerStatePolicy) { "Training backend optimizer state policy mismatch" }
        return JsonObject().apply {
            addProperty("optimizerStatePolicy", optimizerStatePolicy)
            add("parameterScope", JsonObject().apply {
                addProperty("mode", "full-model")
                add("trainableParameters", JsonArray().apply { parameters.layout.forEach { add(it.name) } })
            })
        }
    }
}

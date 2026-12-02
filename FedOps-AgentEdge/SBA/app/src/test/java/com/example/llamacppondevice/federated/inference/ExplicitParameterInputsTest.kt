package com.example.llamacppondevice.federated.inference

import com.example.llamacppondevice.federated.flower.*
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ExplicitParameterInputsTest {
    private val fingerprint = "f".repeat(64)
    private fun bridge(count: Int): ExplicitParameterInputs {
        val rows = (0 until count).joinToString(",") { """{"index":$it,"pytorchName":"layer$it","onnxInput":"p$it","shape":[2,3],"dtype":"float32"}""" }
        return ExplicitParameterInputs(JsonParser.parseString("""{"schemaVersion":3,"mode":"explicit-parameter-inputs","modelInput":"features","parameterSignatureFingerprint":"$fingerprint","parameters":[$rows]}""").asJsonObject, fingerprint)
    }
    private fun params(count: Int) = FlowerParameters((0 until count).map { FlowerTensor("layer$it", intArrayOf(2,3), FloatArray(6) { it.toFloat() }) })
    @Test fun differentTaskLayouts() { for (count in listOf(2, 5, 17)) assertEquals(count, bridge(count).fromGlobalParameters(params(count)).size) }
    @Test fun reorderedGlobalParametersRejected() {
        try { bridge(2).fromGlobalParameters(FlowerParameters(params(2).tensors.reversed())); fail("Expected signature rejection") } catch (expected: IllegalArgumentException) { }
    }
    @Test fun incompleteGlobalParametersRejected() {
        try { bridge(5).fromGlobalParameters(params(2)); fail("Expected full parameter rejection") } catch (expected: IllegalArgumentException) { }
    }
    @Test fun invalidValuesRejected() {
        val p = params(2); p.tensors[0].values[0] = Float.NaN
        try { bridge(2).fromGlobalParameters(p); fail("Expected numeric rejection") } catch (expected: IllegalArgumentException) { }
    }
    @Test fun exportedInputsDoNotAliasGlobalParameters() {
        val p = params(2); val mapped = bridge(2).fromGlobalParameters(p)
        mapped.getValue("p0").values[0] = 99f
        assertEquals(0f, p.tensors[0].values[0], 0f)
    }
    @Test fun modelContractMustMatchMapping() {
        val rows = (0 until 2).joinToString(",") { """{"name":"layer$it","dtype":"float32","shape":[2,3]}""" }
        val contract = JsonParser.parseString("""{"parameterSignatureFingerprint":"$fingerprint","parameters":[$rows]}""").asJsonObject
        bridge(2).validateModelContract(contract)
        contract.getAsJsonArray("parameters")[0].asJsonObject.addProperty("name", "wrong")
        try { bridge(2).validateModelContract(contract); fail("Mismatched contract accepted") } catch (expected: IllegalArgumentException) { }
    }
}

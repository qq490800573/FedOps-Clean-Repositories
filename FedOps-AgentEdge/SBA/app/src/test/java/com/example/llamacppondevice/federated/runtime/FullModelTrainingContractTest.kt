package com.example.llamacppondevice.federated.runtime

import com.example.llamacppondevice.federated.flower.*
import com.google.gson.JsonParser
import com.example.llamacppondevice.federated.device.DeviceParameterContract
import org.junit.Assert.*
import org.junit.Test

class FullModelTrainingContractTest {
    private fun contract(count: Int = 2, policy: String = "reset-each-fit", scopeCount: Int = count, dtype: String = "float32"): FullModelTrainingContract {
        val rows = (0 until count).joinToString(",") { """{"name":"layer$it","dtype":"$dtype","shape":[2,3]}""" }
        val names = (0 until scopeCount).joinToString(",") { "\"layer$it\"" }
        return FullModelTrainingContract(JsonParser.parseString("""{"parameterSignatureFingerprint":"${"a".repeat(64)}","parameters":[$rows]}""").asJsonObject,
            JsonParser.parseString("""{"optimizerStatePolicy":"$policy","parameterScope":{"mode":"full-model","trainableParameters":[$names]}}""").asJsonObject)
    }
    private fun params(count: Int) = FlowerParameters((0 until count).map { FlowerTensor("layer$it",intArrayOf(2,3),FloatArray(6)) })
    private fun rejects(block: () -> Unit) { try { block(); fail("Expected contract rejection") } catch(expected: IllegalArgumentException) { } }
    @Test fun genericLayoutsValidateFullFitInsAndFitRes() { for(n in listOf(2,5,17)) { contract(n).validateFitIns(params(n)); contract(n).validateFitRes(params(n)) } }
    @Test fun partialFitResAndWrongOrderRejected() { rejects { contract().validateFitRes(params(1)) }; rejects { contract().validateFitIns(FlowerParameters(params(2).tensors.reversed())) } }
    @Test fun partialTrainableScopeRejected() { rejects { contract(scopeCount=1) } }
    @Test fun nonfiniteExportRejected() { val p=params(2); p.tensors[1].values[0]=Float.NaN; rejects { contract().validateFitRes(p) } }
    @Test fun statePolicyCannotBeSilentlyChanged() { rejects { contract(policy="persist-per-client").executionPolicy("reset-each-fit") }; assertEquals("reset-each-fit",contract().executionPolicy("reset-each-fit").get("optimizerStatePolicy").asString) }
    @Test fun unknownStatePolicyAndDtypeRejected() { rejects { contract(policy="automatic") }; rejects { contract(dtype="float64") } }
    @Test fun layoutDoesNotExposeExpectedShapes() { val c=contract(); c.parameterLayout[0].shape[0]=9; c.validateFitIns(params(2)) }
    @Test fun invalidAndOverflowingDimensionsRejectedWithoutAllocatingParameters() {
        for(shape in listOf("[1.5]","[0]","[-1]","[2147483647,2]")) {
            val model=JsonParser.parseString("""{"parameterSignatureFingerprint":"${"a".repeat(64)}","parameters":[{"name":"weight","dtype":"float32","shape":$shape}]}""").asJsonObject
            rejects { DeviceParameterContract.fromModelContract(model) }
        }
    }
    @Test fun missingOptimizerStateRejected() {
        val model=JsonParser.parseString("""{"parameterSignatureFingerprint":"${"a".repeat(64)}","parameters":[{"name":"weight","dtype":"float32","shape":[1]}]}""").asJsonObject
        rejects { FullModelTrainingContract(model,JsonParser.parseString("{}").asJsonObject) }
    }
}

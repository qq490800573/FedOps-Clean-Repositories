package com.example.llamacppondevice.engine

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EcgOrtContractTest {
    private fun json(name: String) = JSONObject(javaClass.getResource("/ecg-r6/$name.json")!!.readText())
    private fun contract(mapping: JSONObject = json("mapping")) = EcgOrtContract(json("manifest"), mapping,
        JSONObject("""{"modelInput":"ecg","modelOutput":"logits"}"""))
    @Test fun exactR6LayoutAndFiniteRoundtripValidation() {
        val c = contract()
        assertEquals(14, c.layout.size)
        assertEquals(85541, c.layout.map { it.shape.fold(1) { a, b -> a * b } }.sum())
        val parameters = FlowerParameters(c.layout.map { FlowerTensor(it.name, it.shape, FloatArray(it.shape.fold(1) { a, b -> a * b })) })
        c.validate(parameters)
        assertThrows(IllegalArgumentException::class.java) { c.validate(FlowerParameters(parameters.tensors.reversed())) }
        assertThrows(IllegalArgumentException::class.java) { c.validate(FlowerParameters(parameters.tensors.dropLast(1))) }
        parameters.tensors[0].values[0] = Float.NaN
        assertThrows(IllegalArgumentException::class.java) { c.validate(parameters) }
    }
    @Test fun rejectWrongDtypeShapeNameAndOrder() {
        for ((field, value) in listOf("dtype" to "float64", "index" to 1, "ortCheckpointName" to "other", "sourceName" to "other")) {
            val mapping = json("mapping"); mapping.getJSONArray("parameters").getJSONObject(0).put(field, value)
            assertThrows(IllegalArgumentException::class.java) { contract(mapping) }
        }
        val mapping = json("mapping");mapping.getJSONArray("parameters").getJSONObject(0).getJSONArray("shape").put(0, 31)
        assertThrows(IllegalArgumentException::class.java) { contract(mapping) }
    }
    @Test fun requireFreshOptimizerStateAndExactRuntime() {
        val mapping = json("mapping").put("optimizerStatePolicy", "resume-last-round")
        assertThrows(IllegalArgumentException::class.java) { contract(mapping) }
        val manifest = json("manifest")
        manifest.getJSONObject("deviceBundle").getJSONObject("runtime").put("version", "1.19.2")
        assertThrows(IllegalArgumentException::class.java) { EcgOrtContract(manifest, json("mapping"), JSONObject("""{"modelInput":"ecg","modelOutput":"logits"}""")) }
    }
}

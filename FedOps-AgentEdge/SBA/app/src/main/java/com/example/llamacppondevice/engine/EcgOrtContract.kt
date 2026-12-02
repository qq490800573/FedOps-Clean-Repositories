package com.example.llamacppondevice.engine

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout
import org.json.JSONObject
import java.io.File

/** Data/parameter adapter only. Numerical training remains in GenericOrtFederatedTrainer. */
internal class EcgOrtContract(manifest: JSONObject, mapping: JSONObject, inference: JSONObject) {
    val featureName: String = inference.getString("modelInput")
    val predictionName: String = inference.getString("modelOutput")
    val layout: List<FlowerTensorLayout>
    init {
        val bundle = manifest.getJSONObject("deviceBundle")
        val runtime = bundle.getJSONObject("runtime")
        require(bundle.getString("schemaVersion") == "1.2.0")
        require(runtime.getString("id") == "onnxruntime-training-cpu" && runtime.getString("version") == "1.19.2+fedops.1")
        require(mapping.getString("order") == "source-parameter-signature" && mapping.getString("optimizerStatePolicy") == "reset-per-fit-ins")
        val expected = bundle.getJSONObject("modelContract").getJSONArray("parameters")
        val actual = mapping.getJSONArray("parameters")
        require(expected.length() == 14 && actual.length() == expected.length())
        val names = mutableSetOf<String>()
        layout = List(actual.length()) { index ->
            val row = actual.getJSONObject(index)
            val spec = expected.getJSONObject(index)
            val name = spec.getString("name")
            require(names.add(name) && row.getInt("index") == index && row.getString("sourceName") == name && row.getString("ortCheckpointName") == name)
            require(row.getString("dtype") == "float32" && spec.getString("dtype") == "float32")
            val shape = spec.getJSONArray("shape").let { a -> IntArray(a.length()) { a.getInt(it) } }
            require(shape.isNotEmpty() && shape.all { it > 0 } && shape.fold(1L) { a, b -> a * b } <= 10000000)
            require(row.getJSONArray("shape").let { a -> IntArray(a.length()) { a.getInt(it) } }.contentEquals(shape))
            FlowerTensorLayout(name, shape)
        }
    }
    fun validate(parameters: FlowerParameters) {
        require(parameters.tensors.size == layout.size) { "Expected all 14 ECG tensors" }
        parameters.tensors.zip(layout).forEach { (tensor, spec) ->
            require(tensor.name == spec.name && tensor.shape.contentEquals(spec.shape)) { "ECG parameter name/order/shape mismatch" }
            require(tensor.values.size.toLong() == spec.shape.fold(1L) { a, b -> a * b } && tensor.values.all(Float::isFinite)) { "ECG parameter values invalid" }
        }
    }
    companion object {
        fun load(root: File): EcgOrtContract = EcgOrtContract(
            JSONObject(File(root, "installed-manifest.json").readText()),
            JSONObject(File(root, "contracts/training_parameter_mapping.json").readText()),
            JSONObject(File(root, "contracts/parameter_mapping.json").readText())
        )
    }
}

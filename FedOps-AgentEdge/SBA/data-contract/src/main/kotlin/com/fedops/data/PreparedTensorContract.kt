package com.fedops.data

import org.json.JSONArray
import org.json.JSONObject

fun isPreparedRegressionContract(contract: JSONObject): Boolean =
    contract.optString("schemaVersion") == "1.2.0" && !contract.has("scope") &&
        contract.getJSONObject("model").optString("format") == "fedops.declarative-torch-graph:v1"

private fun elementCount(shape: JSONArray): Int {
    var count = 1
    for (i in 0 until shape.length()) {
        val value = shape.get(i)
        require(value is Int || value is Long) { "TENSOR_DIMENSION_MUST_BE_INTEGER" }
        val dimension = (value as Number).toLong()
        require(dimension in 1..16_000_000 && count <= 16_000_000 / dimension) {
            "TENSOR_SHAPE_INVALID_OR_TOO_LARGE"
        }
        count *= dimension.toInt()
    }
    return count
}

/** A declaration of user-supplied tensor stage; it does not attest Python execution. */
fun preparedRegressionDataBinding(contract: JSONObject): JSONObject {
    require(isPreparedRegressionContract(contract)) { "GENERIC_REGRESSION_CONTRACT_REQUIRED" }
    val data = contract.getJSONObject("data")
    val input = data.getJSONObject("input")
    val target = data.getJSONObject("target")
    val model = contract.getJSONObject("model")
    require(data.getString("inputStage") == "source-preprocessed-tensor" &&
        data.getJSONArray("preprocessing").length() == 0) { "SOURCE_DATA_STAGE_UNSUPPORTED" }
    require(input.getString("dtype") == "float32" &&
        model.getJSONObject("input").getString("dtype") == "float32" &&
        target.getString("dtype") == "float32" && target.getString("semantic") == "continuous" &&
        !target.has("classes")) { "REGRESSION_TENSOR_DTYPE_MISMATCH" }
    val inputShape = input.getJSONArray("shape")
    val targetShape = target.getJSONArray("shape")
    require(inputShape.toString() == model.getJSONObject("input").getJSONArray("shape").toString() &&
        targetShape.toString() == model.getJSONObject("output").getJSONArray("shape").toString()) {
        "REGRESSION_TENSOR_SHAPE_MISMATCH"
    }
    val width = elementCount(inputShape)
    require(elementCount(targetShape) in 1..65536)
    val preprocessing = data.getJSONObject("sourcePreprocessing")
    require(preprocessing.getString("path") == "federated_task/local_training/data_preparation.py" &&
        preprocessing.getString("sha256").matches(Regex("[a-f0-9]{64}"))) {
        "SOURCE_PREPROCESSING_IDENTITY_REQUIRED"
    }
    val features = data.getJSONArray("sourceFeatures")
    val names = org.json.JSONArray()
    val seen = mutableSetOf<String>()
    var featureWidth = 0
    for (i in 0 until features.length()) {
        val feature = features.getJSONObject(i)
        val name = feature.getString("name")
        require(name.isNotBlank() && seen.add(name)) { "SOURCE_FEATURE_ORDER_INVALID" }
        names.put(name)
        featureWidth = Math.addExact(featureWidth,
            elementCount(feature.getJSONArray("shape")))
    }
    require(featureWidth == width) { "SOURCE_FEATURE_LAYOUT_UNSUPPORTED" }
    return JSONObject().put("schemaVersion", "1.0.0")
        .put("stage", "source-preprocessed-tensor")
        .put("sourcePreprocessingPath", preprocessing.getString("path"))
        .put("sourcePreprocessingSha256", preprocessing.getString("sha256"))
        .put("featureOrder", names).put("inputShape", inputShape).put("inputDtype", "float32")
        .put("targetShape", targetShape).put("targetDtype", "float32")
}


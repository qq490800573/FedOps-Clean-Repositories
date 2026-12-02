package com.example.llamacppondevice.federated.inference

import com.google.gson.JsonObject

/** Role/version selection is explicit. A training graph is never an inference fallback. */
internal fun inferenceArtifactPath(manifest: JsonObject): String {
    val sourceBound = manifest.get("schemaVersion")?.asString == "2.0.0"
    val expectedProvider = if (sourceBound) "onnxruntime-training-cpu" else "android-onnx-explicit-parameter-inference"
    require(manifest.get("runtimeProviderId")?.asString == expectedProvider) { "INFERENCE_RUNTIME_PROVIDER_UNSUPPORTED" }
    val role = if (sourceBound) "inference-model" else "inference"
    val models = manifest.getAsJsonArray("downloads").map { it.asJsonObject }.filter {
        it.get("role")?.asString == role && it.get("path")?.asString?.endsWith(".onnx") == true
    }
    require(models.size == 1) { "INFERENCE_GRAPH_MISSING_OR_AMBIGUOUS" }
    val path = models.single().get("path").asString
    require(!path.startsWith('/') && !path.contains('\\') && path.split('/').none { it in setOf("", ".", "..") }) { "INFERENCE_GRAPH_PATH_INVALID" }
    return path
}

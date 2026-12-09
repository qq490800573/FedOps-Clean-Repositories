package com.example.llamacppondevice.toolai

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Performs only device-side integrity and runtime compatibility checks. */
internal class ToolAiBundleValidator {
    fun validate(directory: File, expectedToolId: String, parameterFileName: String?) {
        val manifestFile = File(directory, TOOL_MANIFEST_FILE)
        val scalerFile = File(directory, SCALER_FILE)
        val modelFile = File(directory, BASE_MODEL_FILE)
        require(manifestFile.isFile && scalerFile.isFile && modelFile.isFile) {
            "Tool Bundle 필수 파일이 누락되었습니다"
        }

        val manifest = JSONObject(manifestFile.readText())
        require(manifest.getJSONObject("tool").getString("id") == expectedToolId) {
            "Tool ID가 요청과 일치하지 않습니다"
        }
        val featureCount = manifest.getJSONArray("input").length()
        require(featureCount > 0) { "Tool 입력이 비어 있습니다" }
        manifest.getJSONObject("inputPolicy")
        manifest.getJSONObject("output")

        val scaler = JSONObject(scalerFile.readText())
        val xMean = scaler.getJSONArray("xMean")
        val xStd = scaler.getJSONArray("xStd")
        require(xMean.length() == featureCount && xStd.length() == featureCount) {
            "Tool 입력과 scaler가 일치하지 않습니다"
        }
        require((0 until featureCount).all { index ->
            xMean.getDouble(index).isFinite() &&
                xStd.getDouble(index).isFinite() &&
                xStd.getDouble(index) > 0.0
        }) { "scaler 값이 올바르지 않습니다" }
        require(
            scaler.getDouble("yMean").isFinite() &&
                scaler.getDouble("yStd").isFinite() &&
                scaler.getDouble("yStd") > 0.0
        ) {
            "scaler 출력 값이 올바르지 않습니다"
        }

        validateOnnx(modelFile, featureCount)
        parameterFileName?.let { validateParameters(File(directory, it), modelFile) }
        File(directory, TASK_MANIFEST_FILE).takeIf(File::isFile)?.let { JSONObject(it.readText()) }
    }

    private fun validateOnnx(modelFile: File, featureCount: Int) {
        val environment = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            environment.createSession(modelFile.absolutePath, options).use { session ->
                require(session.inputInfo.size == 1) { "ONNX 입력 개수를 지원하지 않습니다" }
                val input = session.inputInfo.values.single().info as? TensorInfo
                    ?: throw IllegalArgumentException("ONNX 입력이 Tensor가 아닙니다")
                require(input.type == OnnxJavaType.FLOAT) { "ONNX 입력은 float32여야 합니다" }
                val modelFeatureCount = input.shape.lastOrNull()?.takeIf { it > 0L }
                require(modelFeatureCount == null || modelFeatureCount == featureCount.toLong()) {
                    "ONNX와 Tool 입력 개수가 일치하지 않습니다"
                }
                require(session.outputInfo.isNotEmpty()) { "ONNX 출력이 없습니다" }
                require(session.outputInfo.values.all { (it.info as? TensorInfo)?.type == OnnxJavaType.FLOAT }) {
                    "ONNX 출력은 float32 Tensor여야 합니다"
                }
            }
        }
    }

    private fun validateParameters(parameterFile: File, modelFile: File) {
        require(parameterFile.isFile) { "글로벌 파라미터 파일이 없습니다" }
        val parameters = JSONObject(parameterFile.readText())
        require(parameters.getString("modelType") == PARAMETER_MODEL_TYPE) {
            "지원하지 않는 파라미터 형식입니다"
        }
        require(parameters.getString("baseModelSha256").equals(sha256(modelFile), ignoreCase = true)) {
            "파라미터와 기본 ONNX가 일치하지 않습니다"
        }
        require(parameters.getJSONArray("tensors").length() > 0) {
            "글로벌 파라미터가 비어 있습니다"
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TOOL_MANIFEST_FILE = "tool.json"
        const val TASK_MANIFEST_FILE = "task.json"
        const val BASE_MODEL_FILE = "model.onnx"
        const val SCALER_FILE = "scaler.json"
        const val PARAMETER_MODEL_TYPE = "onnx_parameters"
    }
}

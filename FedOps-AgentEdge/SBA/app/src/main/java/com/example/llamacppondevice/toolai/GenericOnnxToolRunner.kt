package com.example.llamacppondevice.toolai

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import org.json.JSONObject

class GenericOnnxToolRunner : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val sessions = mutableMapOf<String, LoadedSession>()
    private var closed = false

    @Synchronized
    fun run(model: ToolModel, input: ToolAiExecutionInput): ToolAiExecutionResult {
        check(!closed) { "Generic ONNX Tool runner is closed" }
        if (input.tensors.map(ToolAiTensor::name).distinct().size != input.tensors.size) {
            throw ToolAiInputException("Manifest tensor names must be unique")
        }

        input.tensors.forEach(::validateInputTensor)
        val session = sessionFor(model).session
        val scaler = scalerFor(model)
        val resolvedInputs = resolveInputNames(input.tensors, session)
        val unknownInputNames = resolvedInputs
            .map(ToolAiTensor::name)
            .filterNot(session.inputNames::contains)
        if (unknownInputNames.isNotEmpty()) {
            throw ToolAiInputException(
                "Unknown ONNX input tensor(s): ${unknownInputNames.joinToString()}"
            )
        }
        val suppliedInputNames = resolvedInputs.map(ToolAiTensor::name).toSet()
        val missingInputNames = session.inputNames.filterNot(suppliedInputNames::contains)
        if (missingInputNames.isNotEmpty()) {
            throw ToolAiInputException(
                "Missing ONNX input tensor(s): ${missingInputNames.joinToString()}"
            )
        }

        val tensors = linkedMapOf<String, OnnxTensor>()
        try {
            resolvedInputs.forEach { tensor ->
                val normalizedValues = scaler.normalize(tensor)
                tensors[tensor.name] = OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(normalizedValues),
                    tensor.shape.toLongArray()
                )
            }
            session.run(tensors).use { result ->
                val outputs = result.map { (name, value) -> outputTensor(name, value, scaler, input.outputTransform) }
                return ToolAiExecutionResult(toolId = model.toolId, outputs = outputs)
            }
        } finally {
            tensors.values.forEach(OnnxTensor::close)
        }
    }

    private fun resolveInputNames(
        tensors: List<ToolAiTensor>,
        session: OrtSession
    ): List<ToolAiTensor> {
        if (tensors.size == 1 && tensors.single().name == FEATURES_TENSOR_NAME && session.inputNames.size == 1) {
            return listOf(tensors.single().copy(name = session.inputNames.single()))
        }
        return tensors
    }

    @Synchronized
    fun evict(modelId: String) {
        sessions.remove(modelId)?.close()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        sessions.values.forEach(LoadedSession::close)
        sessions.clear()
        environment.close()
        closed = true
    }

    private fun sessionFor(model: ToolModel): LoadedSession = sessions.getOrPut(model.id) {
        check(model.filePath.isNotBlank()) { "Tool AI model path is empty: ${model.id}" }
        val modelFile = File(model.filePath)
        check(modelFile.isFile) { "Tool AI model file does not exist: ${model.filePath}" }
        if (modelFile.extension.equals("onnx", ignoreCase = true)) {
            OrtSession.SessionOptions().use { options ->
                LoadedSession(environment.createSession(modelFile.absolutePath, options), emptyList())
            }
        } else {
            parameterizedSession(modelFile)
        }
    }

    private fun parameterizedSession(parameterFile: File): LoadedSession {
        val document = JSONObject(parameterFile.readText())
        require(document.getString("modelType") == PARAMETER_MODEL_TYPE) {
            "Unsupported Tool AI parameter document: ${parameterFile.name}"
        }
        val baseModel = File(parameterFile.parentFile, document.optString("baseModelFile", MODEL_FILE_NAME))
        require(baseModel.isFile) { "Tool AI base ONNX model is missing: ${baseModel.absolutePath}" }
        val expectedHash = document.getString("baseModelSha256")
        require(expectedHash.equals(sha256(baseModel), ignoreCase = true)) {
            "Tool AI parameters do not match the base ONNX model"
        }

        val tensors = mutableListOf<OnnxTensor>()
        return try {
            OrtSession.SessionOptions().use { options ->
                val array = document.getJSONArray("tensors")
                val names = mutableSetOf<String>()
                repeat(array.length()) { index ->
                    val tensor = array.getJSONObject(index)
                    val name = tensor.getString("name")
                    require(name.isNotBlank() && names.add(name)) {
                        "Duplicate or blank Tool AI initializer name: $name"
                    }
                    require(tensor.getString("dataType") == DATA_TYPE_FLOAT32) {
                        "Unsupported Tool AI initializer type: $name"
                    }
                    val shapeArray = tensor.getJSONArray("shape")
                    val shape = LongArray(shapeArray.length()) { shapeArray.getLong(it) }
                    require(shape.all { it > 0L }) {
                        "Invalid Tool AI initializer shape: $name"
                    }
                    val valueArray = tensor.getJSONArray("values")
                    val expectedCount = shape.fold(1L, Math::multiplyExact)
                    require(expectedCount == valueArray.length().toLong()) {
                        "Tool AI initializer value count mismatch: $name"
                    }
                    val values = FloatArray(valueArray.length()) { valueIndex ->
                        valueArray.getDouble(valueIndex).toFloat().also { value ->
                            require(value.isFinite()) { "Non-finite Tool AI initializer: $name" }
                        }
                    }
                    val onnxTensor = OnnxTensor.createTensor(
                        environment,
                        FloatBuffer.wrap(values),
                        shape
                    )
                    tensors += onnxTensor
                    options.addInitializer(name, onnxTensor)
                }
                require(tensors.isNotEmpty()) { "Tool AI parameter document has no tensors" }
                LoadedSession(
                    environment.createSession(baseModel.absolutePath, options),
                    tensors.toList()
                )
            }
        } catch (t: Throwable) {
            tensors.forEach(OnnxTensor::close)
            throw t
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { byte -> "%02x".format(byte) }

    private fun validateInputTensor(tensor: ToolAiTensor) {
        if (tensor.name.isBlank()) {
            throw ToolAiInputException("Manifest tensor name is empty")
        }
        if (tensor.dataType != DATA_TYPE_FLOAT32) {
            throw ToolAiInputException(
                "Unsupported tensor data type for ${tensor.name}: ${tensor.dataType}"
            )
        }
        if (tensor.values.any { !it.isFinite() }) {
            throw ToolAiInputException("Tensor ${tensor.name} contains a non-finite value")
        }
        val elementCount = try {
            elementCount(tensor.shape, tensor.name)
        } catch (e: IllegalStateException) {
            throw ToolAiInputException(e.message ?: "Invalid tensor shape: ${tensor.name}", e)
        }
        if (elementCount != tensor.values.size.toLong()) {
            throw ToolAiInputException(
                "Tensor ${tensor.name} shape does not match its value count"
            )
        }
    }

    private fun outputTensor(
        name: String,
        value: OnnxValue,
        scaler: ToolScaler,
        outputTransform: String?
    ): ToolAiTensor {
        val info = value.info as? TensorInfo
            ?: throw IllegalStateException("ONNX output $name is not a tensor")
        require(info.type == OnnxJavaType.FLOAT) {
            "ONNX output $name is not float32"
        }
        val shape = info.shape.toList()
        val values = mutableListOf<Float>()
        flattenFloatOutput(name, value.value, values)
        val denormalized =
            values.map(
                scaler::denormalizeOutput
            )

        val transformed =
            when (
                outputTransform
            ) {
                "softmax" ->
                    softmax(
                        denormalized
                    )

                else ->
                    denormalized.map {
                        transformedOutput(
                            it,
                            outputTransform
                        )
                    }
            }

        require(
            transformed.all {
                it.isFinite()
            }
        ) {
            "ONNX output $name contains a non-finite value"
        }

        require(
            elementCount(
                shape,
                name
            ) == values.size.toLong()
        ) {
            "ONNX output $name shape does not match its value count"
        }

        return ToolAiTensor(
            name = name,
            dataType = DATA_TYPE_FLOAT32,
            shape = shape,
            values = transformed
        )
    }

    private fun softmax(
        values: List<Float>
    ): List<Float> {
        if (
            values.isEmpty()
        ) {
            return values
        }

        val maxValue =
            values.maxOrNull()
                ?: 0f

        val exponentials =
            values.map { value ->
                kotlin.math.exp(
                    (value - maxValue)
                        .toDouble()
                )
            }

        val denominator =
            exponentials.sum()

        if (
            !denominator.isFinite() ||
            denominator <= 0.0
        ) {
            throw ToolAiInputException(
                "Unable to calculate softmax output"
            )
        }

        return exponentials.map { value ->
            (value / denominator)
                .toFloat()
        }
    }

    private fun transformedOutput(value: Float, transform: String?): Float = when (transform) {
        null, "identity" -> value
        "expm1" -> kotlin.math.expm1(value.toDouble()).toFloat()
        else -> throw ToolAiInputException("Unsupported Tool output transform: $transform")
    }

    private fun flattenFloatOutput(name: String, value: Any?, destination: MutableList<Float>) {
        when (value) {
            is Float -> destination += value
            is FloatArray -> destination.addAll(value.toList())
            is Array<*> -> value.forEach { nested ->
                flattenFloatOutput(name, nested, destination)
            }
            else -> throw IllegalStateException(
                "ONNX output $name is not a float32 scalar or fixed-size array"
            )
        }
    }

    private fun elementCount(shape: List<Long>, name: String): Long {
        var count = 1L
        shape.forEach { dimension ->
            check(dimension > 0L) { "Tensor $name has a dynamic or non-positive dimension" }
            check(count <= Long.MAX_VALUE / dimension) {
                "Tensor $name shape is too large"
            }
            count *= dimension
        }
        return count
    }

    private fun scalerFor(model: ToolModel): ToolScaler {
        val modelFile = File(model.filePath)
        val scalerFile = File(modelFile.parentFile, SCALER_FILE_NAME)
        check(scalerFile.isFile) { "Tool AI scaler is missing: ${scalerFile.absolutePath}" }
        return ToolScaler.fromJson(scalerFile.readText())
    }

    private companion object {
        const val FEATURES_TENSOR_NAME = "features"
        const val DATA_TYPE_FLOAT32 = "float32"
        const val SCALER_FILE_NAME = "scaler.json"
        const val MODEL_FILE_NAME = "model.onnx"
        const val PARAMETER_MODEL_TYPE = "onnx_parameters"
    }
}

private data class LoadedSession(
    val session: OrtSession,
    val initializers: List<OnnxTensor>
) : AutoCloseable {
    override fun close() {
        try {
            session.close()
        } finally {
            initializers.forEach(OnnxTensor::close)
        }
    }
}

private data class ToolScaler(
    val xMean: List<Float>,
    val xStd: List<Float>,
    val yMean: Float,
    val yStd: Float
) {
    fun normalize(tensor: ToolAiTensor): FloatArray {
        val featureCount = tensor.shape.last().toInt()
        require(xMean.size == featureCount && xStd.size == featureCount) {
            "Tool AI scaler size must match the input feature count ($featureCount)"
        }
        return FloatArray(tensor.values.size) { index ->
            ((tensor.values[index] - xMean[index % featureCount]) / xStd[index % featureCount])
        }
    }

    fun denormalizeOutput(value: Float): Float = value * yStd + yMean

    companion object {
        fun fromJson(rawJson: String): ToolScaler {
            val json = JSONObject(rawJson)
            val xMean = json.getJSONArray("xMean").toFiniteFloatList("xMean")
            val xStd = json.getJSONArray("xStd").toFiniteFloatList("xStd")
            require(xMean.isNotEmpty() && xMean.size == xStd.size) {
                "Tool AI scaler xMean and xStd must have the same non-zero length"
            }
            require(xStd.all { it > 0f }) { "Tool AI scaler xStd must be positive" }
            val yMean = json.getDouble("yMean").toFloat()
            val yStd = json.getDouble("yStd").toFloat()
            require(yMean.isFinite() && yStd.isFinite() && yStd > 0f) {
                "Tool AI scaler yMean/yStd are invalid"
            }
            return ToolScaler(xMean, xStd, yMean, yStd)
        }
    }
}

private fun org.json.JSONArray.toFiniteFloatList(name: String): List<Float> = List(length()) { index ->
    val value = get(index)
    require(value is Number && value.toDouble().isFinite()) { "$name[$index] must be finite" }
    value.toFloat().also { require(it.isFinite()) { "$name[$index] is outside float32 range" } }
}

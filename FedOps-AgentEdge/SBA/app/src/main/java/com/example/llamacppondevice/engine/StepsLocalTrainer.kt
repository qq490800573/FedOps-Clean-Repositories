package com.example.llamacppondevice.engine

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.expm1
import kotlin.math.ln1p
import kotlin.math.sin
import kotlin.math.sqrt

data class StepsLocalTrainingResult(
    val success: Boolean,
    val message: String,
    val sampleCount: Int,
    val sequenceCount: Int,
    val featureCount: Int,
    val epochs: Int,
    val finalLoss: Double,
    val modelFilePath: String?,
    val finalTrainLoss: Double? = null,
    val finalTestLoss: Double? = null,
    val trainSequenceCount: Int = 0,
    val testSequenceCount: Int = 0
)

class StepsLocalTrainer(
    private val context: Context
) {
    companion object {
        private const val TAG = "StepsLocalTrainer"
        private const val DEFAULT_EPOCHS = 3
        private const val DEFAULT_LR = 0.01f
        private const val EPS = 1e-6f
    }

    private val runner = StepsTrainingRunner()
    private var lastParameters: StepsLinearParameters? = null
    private var lastScaler: StepsScaler? = null

    init {
        lastScaler = loadRegistryScaler()
        loadPersistedParameters()?.let {
            lastParameters = it
            Log.i(TAG, "STEPS_INITIAL_GLOBAL_PARAMS_SOURCE=file tensorCount=${it.tensors.size}")
        } ?: Log.i(TAG, "STEPS_INITIAL_GLOBAL_PARAMS_SOURCE=none")
    }

    fun getParameters(): StepsLinearParameters? {
        lastParameters?.tensors?.forEachIndexed { index, tensor ->
            Log.i(TAG, "STEPS_PARAMS_IN_MEMORY[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}")
        } ?: Log.i(TAG, "STEPS_PARAMS_IN_MEMORY none")
        return lastParameters
    }

    fun setParameters(params: StepsLinearParameters) {
        lastParameters = StepsLinearParameterLayout.fromTensorList(params.tensors)
        saveParameterSnapshot(lastParameters!!, lastScaler)
    }

    fun canPredict(): Boolean = lastParameters != null && lastScaler != null

    fun predictNextStepsFromRawData(
        stepsWindow: FloatArray,
        startHour: Int,
        startDow: Int
    ): Float {
        val params = lastParameters ?: throw IllegalStateException("Steps FL parameters are not available")
        val scaler = lastScaler ?: throw IllegalStateException("Steps FL scaler is not available")
        require(stepsWindow.isNotEmpty()) { "stepsWindow is empty" }

        val lastIndex = stepsWindow.lastIndex
        val hourRaw = startHour + lastIndex
        val hour = ((hourRaw % 24) + 24) % 24
        val dayInc = Math.floorDiv(hourRaw, 24)
        val dow = ((startDow + dayInc) % 7 + 7) % 7
        val features = buildFeatureFromWindow(stepsWindow, hour, dow)
        val x = FloatArray(features.size) { idx ->
            normalize(features[idx], scaler.xMean[idx], scaler.xStd[idx])
        }
        val yNorm = dot(params.tensors[0].values, x) + params.tensors[1].values[0]
        val logPrediction = yNorm * scaler.yStd + scaler.yMean
        return expm1(logPrediction.toDouble()).toFloat().coerceAtLeast(0f)
    }

    fun train(
        payloadJson: String,
        serverParameters: StepsLinearParameters? = null,
        epochsOverride: Int? = null,
        onStatus: (String) -> Unit
    ): StepsLocalTrainingResult {
        serverParameters?.let { setParameters(it) }

        val rows = runner.parseRows(payloadJson)
        val samples = runner.buildSamples(rows)
        if (samples.isEmpty()) {
            return StepsLocalTrainingResult(
                success = false,
                message = "No valid steps training samples",
                sampleCount = rows.size,
                sequenceCount = 0,
                featureCount = StepsTrainingRunner.FEATURE_COUNT,
                epochs = 0,
                finalLoss = Double.NaN,
                modelFilePath = null
            )
        }

        val scaler = loadRegistryScaler()
        lastScaler = scaler
        val trainCount = maxOf(1, (samples.size * 0.8).toInt())
        val trainSamples = samples.take(trainCount)
        val testSamples = samples.drop(trainCount).ifEmpty { trainSamples }
        var weights = lastParameters?.tensors?.getOrNull(0)?.values?.copyOf()
            ?: FloatArray(StepsTrainingRunner.FEATURE_COUNT)
        var bias = lastParameters?.tensors?.getOrNull(1)?.values?.getOrNull(0) ?: 0f
        val epochs = (epochsOverride ?: DEFAULT_EPOCHS).coerceIn(1, 50)

        repeat(epochs) { epoch ->
            var lossSum = 0.0
            trainSamples.forEach { sample ->
                val x = normalizeFeatures(sample.features, scaler)
                val transformedTarget = ln1p(sample.targetSteps.coerceAtLeast(0f).toDouble()).toFloat()
                val y = normalize(transformedTarget, scaler.yMean, scaler.yStd)
                val pred = dot(weights, x) + bias
                val error = pred - y
                lossSum += (error * error).toDouble()
                for (i in weights.indices) {
                    weights[i] -= DEFAULT_LR * 2f * error * x[i]
                }
                bias -= DEFAULT_LR * 2f * error
            }
            val epochLoss = lossSum / trainSamples.size
            onStatus("STEPS_LOCAL_EPOCH epoch=${epoch + 1} loss=$epochLoss")
        }

        val params = StepsLinearParameters(
            listOf(
                TensorSpec("linear.weight", intArrayOf(1, StepsTrainingRunner.FEATURE_COUNT), weights),
                TensorSpec("linear.bias", intArrayOf(1), floatArrayOf(bias))
            )
        )
        lastParameters = params
        lastScaler = scaler
        val trainEval = evaluateSamples(trainSamples, params, scaler)
        val testEval = evaluateSamples(testSamples, params, scaler)
        val outFile = saveParameterSnapshot(params, scaler)

        return StepsLocalTrainingResult(
            success = true,
            message = "Steps local training complete",
            sampleCount = rows.size,
            sequenceCount = samples.size,
            featureCount = StepsTrainingRunner.FEATURE_COUNT,
            epochs = epochs,
            finalLoss = trainEval.loss,
            modelFilePath = outFile.absolutePath,
            finalTrainLoss = trainEval.loss,
            finalTestLoss = testEval.loss,
            trainSequenceCount = trainSamples.size,
            testSequenceCount = testSamples.size
        )
    }

    fun evaluate(
        payloadJson: String,
        serverParameters: StepsLinearParameters? = null
    ): LstmEvalResult {
        serverParameters?.let { setParameters(it) }
        val params = lastParameters ?: StepsLinearParameterLayout.zeroParameters()
        val rows = runner.parseRows(payloadJson)
        val samples = runner.buildSamples(rows)
        val scaler = loadRegistryScaler()
        lastScaler = scaler
        return evaluateSamples(samples.ifEmpty { runner.buildSamples(rows) }, params, scaler)
    }

    fun loadParametersFromFile(file: File): Boolean {
        if (!file.exists()) return false
        return runCatching {
            val root = JSONObject(file.readText())
            val tensors = parseTensors(root)
            lastParameters = StepsLinearParameterLayout.fromTensorList(tensors)
            lastScaler = loadRegistryScaler()
            saveParameterSnapshot(lastParameters!!, lastScaler)
            lastScaler != null
        }.getOrDefault(false)
    }

    private fun loadPersistedParameters(): StepsLinearParameters? {
        val file = defaultModelFile()
        if (!file.exists()) return null
        return runCatching {
            val root = JSONObject(file.readText())
            lastScaler = loadRegistryScaler()
            StepsLinearParameterLayout.fromTensorList(parseTensors(root))
        }.getOrNull()
    }

    private fun parseTensors(root: JSONObject): List<TensorSpec> {
        val tensorsJson = root.getJSONArray("tensors")
        return List(tensorsJson.length()) { i ->
            val obj = tensorsJson.getJSONObject(i)
            val shapeJson = obj.getJSONArray("shape")
            val valuesJson = obj.getJSONArray("values")
            TensorSpec(
                name = obj.getString("name"),
                shape = IntArray(shapeJson.length()) { idx -> shapeJson.getInt(idx) },
                values = FloatArray(valuesJson.length()) { idx -> valuesJson.getDouble(idx).toFloat() }
            )
        }
    }

    private fun defaultModelFile(): File {
        return File(
            context.filesDir,
            "tool_ai/mock_registry/steps_prediction/local_parameters.json"
        )
    }

    private fun saveParameterSnapshot(params: StepsLinearParameters, scaler: StepsScaler?): File {
        val file = defaultModelFile()
        file.parentFile?.mkdirs()
        val root = JSONObject()
            .put("modelType", "steps_linear_parameters")
            .put("source", "on_device_steps_fl")
            .put("featureCount", StepsTrainingRunner.FEATURE_COUNT)
            .put("tensorCount", params.tensors.size)
            .put("tensors", tensorsToJson(params.tensors))
        scaler?.let {
            root.put("xMean", JSONArray(it.xMean.toList()))
            root.put("xStd", JSONArray(it.xStd.toList()))
            root.put("yMean", it.yMean)
            root.put("yStd", it.yStd)
        }
        file.writeText(root.toString(2))
        return file
    }

    private fun tensorsToJson(tensors: List<TensorSpec>): JSONArray {
        val arr = JSONArray()
        tensors.forEach { tensor ->
            arr.put(
                JSONObject()
                    .put("name", tensor.name)
                    .put("shape", JSONArray(tensor.shape.toList()))
                    .put("values", JSONArray(tensor.values.toList()))
            )
        }
        return arr
    }

    private fun loadRegistryScaler(): StepsScaler {
        val installedFile = File(
            context.filesDir,
            "tool_ai/mock_registry/steps_prediction/scaler.json"
        )
        val rawJson = if (installedFile.isFile) {
            installedFile.readText()
        } else {
            context.assets.open("mock_registry/steps_prediction/scaler.json")
                .bufferedReader()
                .use { it.readText() }
        }
        val root = JSONObject(rawJson)
        val xMeanJson = root.getJSONArray("xMean")
        val xStdJson = root.getJSONArray("xStd")
        require(
            xMeanJson.length() == StepsTrainingRunner.FEATURE_COUNT &&
                xStdJson.length() == StepsTrainingRunner.FEATURE_COUNT
        ) {
            "Steps registry scaler feature count must be ${StepsTrainingRunner.FEATURE_COUNT}"
        }
        val xMean = FloatArray(xMeanJson.length()) { xMeanJson.getDouble(it).toFloat() }
        val xStd = FloatArray(xStdJson.length()) { xStdJson.getDouble(it).toFloat() }
        val yMean = root.getDouble("yMean").toFloat()
        val yStd = root.getDouble("yStd").toFloat()
        require(xMean.all { it.isFinite() } && xStd.all { it.isFinite() && it > EPS }) {
            "Steps registry scaler xMean/xStd are invalid"
        }
        require(yMean.isFinite() && yStd.isFinite() && yStd > EPS) {
            "Steps registry scaler yMean/yStd are invalid"
        }
        return StepsScaler(xMean, xStd, yMean, yStd)
    }

    private fun evaluateSamples(
        samples: List<StepsTrainingSample>,
        params: StepsLinearParameters,
        scaler: StepsScaler
    ): LstmEvalResult {
        if (samples.isEmpty()) return LstmEvalResult(0.0, 0, 0.0, 0.0, 0.0)
        var mae = 0.0
        var mse = 0.0
        val weights = params.tensors[0].values
        val bias = params.tensors[1].values[0]
        samples.forEach { sample ->
            val x = normalizeFeatures(sample.features, scaler)
            val logPrediction = (dot(weights, x) + bias) * scaler.yStd + scaler.yMean
            val pred = expm1(logPrediction.toDouble()).toFloat().coerceAtLeast(0f)
            val error = pred - sample.targetSteps
            mae += kotlin.math.abs(error).toDouble()
            mse += (error * error).toDouble()
        }
        mae /= samples.size
        mse /= samples.size
        return LstmEvalResult(loss = mse, numExamples = samples.size, mae = mae, mse = mse, rmse = sqrt(mse))
    }

    private fun normalizeFeatures(features: FloatArray, scaler: StepsScaler): FloatArray =
        FloatArray(features.size) { idx -> normalize(features[idx], scaler.xMean[idx], scaler.xStd[idx]) }

    private fun normalize(value: Float, mean: Float, std: Float): Float =
        (value - mean) / (std.takeIf { it > EPS } ?: 1f)

    private fun dot(weights: FloatArray, x: FloatArray): Float {
        var sum = 0f
        for (i in weights.indices) sum += weights[i] * x[i]
        return sum
    }

    private fun buildFeatureFromWindow(stepsWindow: FloatArray, hour: Int, dow: Int): FloatArray {
        val start = maxOf(0, stepsWindow.size - 6)
        val recent = stepsWindow.sliceArray(start until stepsWindow.size)
        val mean = recent.average().toFloat()
        val variance = recent.fold(0f) { acc, value ->
            val diff = value - mean
            acc + diff * diff
        } / recent.size
        val hourRad = (2.0 * PI * (hour / 24.0)).toFloat()
        val dowRad = (2.0 * PI * (dow / 7.0)).toFloat()
        return floatArrayOf(
            stepsWindow.last(),
            sin(hourRad),
            cos(hourRad),
            sin(dowRad),
            cos(dowRad),
            mean,
            sqrt(maxOf(0f, variance))
        )
    }

    private data class StepsScaler(
        val xMean: FloatArray,
        val xStd: FloatArray,
        val yMean: Float,
        val yStd: Float
    )
}

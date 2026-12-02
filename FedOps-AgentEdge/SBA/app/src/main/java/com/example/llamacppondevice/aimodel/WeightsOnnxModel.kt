package com.example.llamacppondevice.aimodel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer

class WeightsOnnxModel(
    private val context: Context,
    private val modelAssetName: String = "mock_registry/weight_prediction/model.onnx",
    private val scalerAssetName: String = "mock_registry/weight_prediction/scaler.json",
) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val scaler: BundleScaler
    val sequenceLength: Int = 5
    val inputSize: Int = 3

    init {
        scaler = loadScaler(scalerAssetName)
        val modelFile = copyAssetToFile(modelAssetName)
        session = env.createSession(modelFile.absolutePath, OrtSession.SessionOptions())
    }

    private fun copyAssetToFile(assetName: String): File {
        val input = context.assets.open(assetName)
        val outFile = File(context.filesDir, assetName)
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { output -> input.copyTo(output) }
        input.close()
        return outFile
    }

    private fun loadScaler(assetName: String): BundleScaler {
        val json = context.assets.open(assetName).bufferedReader().use { it.readText() }
        return Gson().fromJson(json, BundleScaler::class.java)
    }

    /**
     * Predicts next day weight based on 5 days of history
     *
     * @param historyData: Array of 5 days history, each day has [DateNumeric, WeightKg, BMI]
     * @return Predicted weight in kg
     */
    fun predictNext(historyData: Array<FloatArray>): Float {
        val seqLen = sequenceLength

        require(historyData.size == seqLen) { "Need $seqLen days of history." }
        require(inputSize == 3) { "Expected 3 input features (DateNumeric, WeightKg, BMI)." }

        historyData.forEach { day ->
            require(day.size == inputSize) { "Each day should have $inputSize features." }
        }

        // Prepare input tensor: shape [1, sequence_length, input_size]
        val x = FloatArray(1 * seqLen * inputSize)
        val eps = 1e-8f

        // Copy and normalize input data
        for (t in 0 until seqLen) {
            for (f in 0 until inputSize) {
                val value = historyData[t][f]
                val mean = scaler.xMean[f]
                val scale = scaler.xStd[f]

                // Standardize: (value - mean) / scale
                x[t * inputSize + f] = (value - mean) / (scale + eps)
            }
        }

        // Create ONNX tensor
        val inputName = session.inputNames.first()
        val shape = longArrayOf(1, seqLen.toLong(), inputSize.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape)

        // Run inference
        val results = session.run(mapOf(inputName to tensor))
        tensor.close()

        // Extract output
        val yNorm: Float = when (val v = results[0].value) {
            is FloatArray -> v[0]
            is Array<*> -> {
                @Suppress("UNCHECKED_CAST")
                val arr1 = v as Array<FloatArray>
                arr1[0][0]
            }
            else -> throw IllegalStateException("Unexpected output type: ${v::class.java}")
        }
        results.close()

        // Denormalize: y = yNorm * scale + mean
        val predictedWeight = yNorm * (scaler.yStd + eps) + scaler.yMean

        return predictedWeight
    }

    /**
     * Helper function to predict weight from raw data
     *
     * @param dates: Array of 5 date numeric values
     * @param weights: Array of 5 weight values in kg
     * @param bmis: Array of 5 BMI values
     * @return Predicted weight in kg
     */
    fun predictFromRawData(dates: FloatArray, weights: FloatArray, bmis: FloatArray): Float {
        val seqLen = sequenceLength
        require(dates.size == seqLen && weights.size == seqLen && bmis.size == seqLen) {
            "All input arrays must have $seqLen elements."
        }

        val historyData = Array(seqLen) { i ->
            floatArrayOf(dates[i], weights[i], bmis[i])
        }

        return predictNext(historyData)
    }

    fun close() {
        session.close()
        env.close()
    }
}

internal data class BundleScaler(
    val xMean: FloatArray,
    val xStd: FloatArray,
    val yMean: Float,
    val yStd: Float
)

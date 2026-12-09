package com.example.llamacppondevice.aimodel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class StepsOnnxModel(
    private val context: Context,
    private val modelAssetName: String = "mock_registry/steps_prediction/model.onnx",
    private val scalerAssetName: String = "mock_registry/steps_prediction/scaler.json",
) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val scaler: BundleScaler
    val windowSize: Int = 48
    val inputSize: Int = 7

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
     * stepsWindow: 최근 window_size(48) 시간의 steps
     * startHour: 첫 시점 hour (0..23)
     * startDow:  첫 시점 day-of-week (0..6, 월=0)
     *
     * 반환: 다음 1시간 steps 예측 (원 스케일)
     */
    fun predictNext(stepsWindow: FloatArray, startHour: Int, startDow: Int): Float {
        require(stepsWindow.size == windowSize) { "Need $windowSize steps." }

        val T = windowSize
        val F = inputSize
        val rollW = 6
        val eps = 1e-6f

        // feature vector order (학습 코드와 동일):
        // [0] Steps
        // [1] sin_hour, [2] cos_hour
        // [3] sin_week, [4] cos_week
        // [5] roll_mean_6h, [6] roll_std_6h

        val x = FloatArray(1 * T * F)

        for (t in 0 until T) {
            // hour/dow 계산 (t가 24를 넘으면 day 증가)
            val hourRaw = startHour + t
            val hour = (hourRaw % 24)
            val dayInc = hourRaw / 24
            val dow = (startDow + dayInc) % 7

            val hourRad = (2.0 * PI * (hour / 24.0)).toFloat()
            val dowRad = (2.0 * PI * (dow / 7.0)).toFloat()

            val sinHour = sin(hourRad)
            val cosHour = cos(hourRad)
            val sinWeek = sin(dowRad)
            val cosWeek = cos(dowRad)

            // rolling stats: 현재 시점 t까지 stepsWindow 내에서 과거 창 사용 (t-rollW+1 .. t)
            val s = stepsWindow[t]
            val start = maxOf(0, t - rollW + 1)
            var sum = 0f
            var sumSq = 0f
            var cnt = 0
            for (k in start..t) {
                val v = stepsWindow[k]
                sum += v
                sumSq += v * v
                cnt += 1
            }
            val mean = sum / cnt
            val var_ = maxOf(0f, (sumSq / cnt) - (mean * mean))
            val std = sqrt(var_)

            val base = t * F
            x[base + 0] = s
            x[base + 1] = sinHour
            x[base + 2] = cosHour
            x[base + 3] = sinWeek
            x[base + 4] = cosWeek
            x[base + 5] = mean
            x[base + 6] = std
        }

        // feature 표준화 (train mean/std)
        val meanF = scaler.xMean
        val stdF = scaler.xStd
        for (t in 0 until T) {
            val base = t * F
            for (f in 0 until F) {
                val v = x[base + f]
                x[base + f] = (v - meanF[f]) / (stdF[f] + eps)
            }
        }

        // ONNX 입력 텐서
        val inputName = session.inputNames.first() // "x"
        val shape = longArrayOf(1, T.toLong(), F.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape)

        // 추론
        val results = session.run(mapOf(inputName to tensor))
        tensor.close()

        val yNorm: Float = when (val v = results[0].value) {
            is FloatArray -> v[0]
            is Array<*> -> {
                // 방어적 처리(모델에 따라 2D로 나올 수도 있음)
                @Suppress("UNCHECKED_CAST")
                val arr1 = v as Array<FloatArray>
                arr1[0][0]
            }
            else -> throw IllegalStateException("Unexpected output type: ${v::class.java}")
        }
        results.close()

        // 역정규화
        val y = yNorm * (scaler.yStd + eps) + scaler.yMean

        // (옵션) log1p 타깃 역변환: expm1(y) = exp(y) - 1
        return (exp(y.toDouble()) - 1.0).toFloat()
    }

    fun close() {
        session.close()
        env.close()
    }
}

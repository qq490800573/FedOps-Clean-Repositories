package com.example.llamacppondevice.engine

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class StepsTrainingRowData(
    val date: String,
    val hour: Int,
    val dow: Int,
    val steps: Float
)

data class StepsTrainingSample(
    val features: FloatArray,
    val targetSteps: Float
)

data class StepsTrainingRunResult(
    val success: Boolean,
    val message: String,
    val sampleCount: Int,
    val sequenceCount: Int,
    val featureCount: Int
)

class StepsTrainingRunner {
    companion object {
        const val FEATURE_COUNT = 7
        private const val ROLL_WINDOW = 6
    }

    fun run(payloadJson: String): StepsTrainingRunResult {
        val rows = parseRows(payloadJson)
        if (rows.size < 2) {
            return StepsTrainingRunResult(
                success = false,
                message = "Not enough hourly steps rows",
                sampleCount = rows.size,
                sequenceCount = 0,
                featureCount = FEATURE_COUNT
            )
        }

        val samples = buildSamples(rows)
        if (samples.isEmpty()) {
            return StepsTrainingRunResult(
                success = false,
                message = "No valid steps training samples",
                sampleCount = rows.size,
                sequenceCount = 0,
                featureCount = FEATURE_COUNT
            )
        }

        return StepsTrainingRunResult(
            success = true,
            message = "Steps training pipeline ready",
            sampleCount = rows.size,
            sequenceCount = samples.size,
            featureCount = FEATURE_COUNT
        )
    }

    fun parseRows(payloadJson: String): List<StepsTrainingRowData> {
        val root = JSONObject(payloadJson)
        val rowsJson = root.getJSONArray("rows")
        val rows = mutableListOf<StepsTrainingRowData>()

        for (i in 0 until rowsJson.length()) {
            val row = rowsJson.getJSONObject(i)
            rows.add(
                StepsTrainingRowData(
                    date = row.getString("date"),
                    hour = row.getInt("hour").coerceIn(0, 23),
                    dow = row.getInt("dow").coerceIn(0, 6),
                    steps = row.getDouble("steps").toFloat().coerceAtLeast(0f)
                )
            )
        }

        return rows.sortedWith(compareBy<StepsTrainingRowData> { it.date }.thenBy { it.hour })
    }

    fun buildSamples(rows: List<StepsTrainingRowData>): List<StepsTrainingSample> {
        if (rows.size < 2) return emptyList()
        return (0 until rows.lastIndex).map { idx ->
            StepsTrainingSample(
                features = buildFeature(rows, idx),
                targetSteps = rows[idx + 1].steps
            )
        }
    }

    fun buildFeature(rows: List<StepsTrainingRowData>, index: Int): FloatArray {
        val row = rows[index]
        val hourRad = (2.0 * PI * (row.hour / 24.0)).toFloat()
        val dowRad = (2.0 * PI * (row.dow / 7.0)).toFloat()
        val start = maxOf(0, index - ROLL_WINDOW + 1)
        val values = rows.subList(start, index + 1).map { it.steps }
        val mean = values.average().toFloat()
        val variance = values.fold(0f) { acc, value ->
            val diff = value - mean
            acc + diff * diff
        } / values.size

        return floatArrayOf(
            row.steps,
            sin(hourRad),
            cos(hourRad),
            sin(dowRad),
            cos(dowRad),
            mean,
            sqrt(maxOf(0f, variance))
        )
    }
}

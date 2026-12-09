package com.example.healthcollector.aidl

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.pow

data class WeightPredictionRow(
    val date: LocalDate,
    val weightKg: Float,
    val heightCm: Float
)

data class HourlyStepsPredictionRow(
    val date: LocalDate,
    val hour: Int,
    val steps: Int
) {
    val dateTime: LocalDateTime
        get() = date.atTime(hour.coerceIn(0, 23), 0)
}

object PredictionInputPayloadBuilder {
    fun buildWeightPayload(rows: List<WeightPredictionRow>, sequenceLength: Int): String {
        val required = sequenceLength.coerceAtLeast(1)
        val validRows = rows
            .filter { it.weightKg > 0f && it.heightCm > 0f }
            .sortedBy { it.date }
            .takeLast(required)

        if (validRows.size < required) {
            return unavailable(
                type = "weight",
                required = required,
                count = validRows.size,
                message = "Not enough weight or height data"
            ).toString()
        }

        return JSONObject()
            .put("type", "weight")
            .put("available", true)
            .put("required", required)
            .put("count", validRows.size)
            .put("dates", JSONArray(validRows.map { it.date.toEpochDay().toFloat() }))
            .put("weights", JSONArray(validRows.map { it.weightKg }))
            .put("bmis", JSONArray(validRows.map { bmi(it.weightKg, it.heightCm) }))
            .toString()
    }

    fun buildStepsPayload(rows: List<HourlyStepsPredictionRow>, windowHours: Int): String {
        val required = windowHours.coerceAtLeast(1)
        val validRows = rows
            .filter { it.hour in 0..23 && it.steps >= 0 }

        val latest = validRows.maxByOrNull { it.dateTime }?.dateTime
            ?: return unavailable(
                type = "steps",
                required = required,
                count = 0,
                message = "No steps data"
            ).toString()
        val start = latest.minusHours((required - 1).toLong())
        val stepsByTime = validRows.associateBy { it.dateTime }
        val window = FloatArray(required) { index ->
            val at = start.plusHours(index.toLong())
            stepsByTime[at]?.steps?.toFloat() ?: 0f
        }

        return JSONObject()
            .put("type", "steps")
            .put("available", true)
            .put("required", required)
            .put("count", window.size)
            .put("stepsWindow", JSONArray(window.toList()))
            .put("startHour", start.hour)
            .put("startDow", dowIndex(start.toLocalDate()))
            .put("windowStart", start.toString())
            .put("windowEnd", latest.toString())
            .toString()
    }

    private fun unavailable(type: String, required: Int, count: Int, message: String): JSONObject =
        JSONObject()
            .put("type", type)
            .put("available", false)
            .put("required", required)
            .put("count", count)
            .put("message", message)

    private fun bmi(weightKg: Float, heightCm: Float): Float {
        val heightM = heightCm / 100f
        return weightKg / heightM.pow(2)
    }

    private fun dowIndex(date: LocalDate): Int {
        val value = date.dayOfWeek.value
        return if (value == 7) 0 else value
    }
}

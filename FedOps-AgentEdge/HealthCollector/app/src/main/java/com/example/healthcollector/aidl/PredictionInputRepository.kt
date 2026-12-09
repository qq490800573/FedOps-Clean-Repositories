package com.example.healthcollector.aidl

import com.example.healthcollector.database.AppDatabase
import org.json.JSONObject
import java.time.LocalDate

class PredictionInputRepository(
    private val db: AppDatabase
) {
    suspend fun buildWeightPredictionInputJson(sequenceLength: Int = DEFAULT_WEIGHT_SEQUENCE_LENGTH): String {
        val required = sequenceLength.coerceIn(1, MAX_WEIGHT_SEQUENCE_LENGTH)
        val latestHeight = db.heightDao().getLatestHeight()
        val heightCm = latestHeight?.value?.toFloatOrNull()
        if (heightCm == null || heightCm <= 0f) {
            return unavailable("weight", required, 0, "No height data")
        }

        val rows = db.weightDao().getLatestWeights(required)
            .mapNotNull { entity ->
                val date = parseDate(entity.recordedAt)
                val weight = entity.value.toFloatOrNull()
                if (date == null || weight == null || weight <= 0f) {
                    null
                } else {
                    WeightPredictionRow(date = date, weightKg = weight, heightCm = heightCm)
                }
            }
        return PredictionInputPayloadBuilder.buildWeightPayload(rows, required)
    }

    suspend fun buildStepsPredictionInputJson(windowHours: Int = DEFAULT_STEPS_WINDOW_HOURS): String {
        val required = windowHours.coerceIn(1, MAX_STEPS_WINDOW_HOURS)
        val source = HEALTH_CONNECT_SOURCE
        val latest = db.stepCountDao().getLatestHourlyStep(source)
            ?: return unavailable("steps", required, 0, "No steps data")
        val latestDate = parseDate(latest.recordedAt)
            ?: return unavailable("steps", required, 0, "Invalid latest steps date")
        val startDate = latestDate.minusDays(((required + 23) / 24).toLong())
        val rows = db.stepCountDao()
            .getStepsForSync(
                startDate = startDate.toString(),
                endDate = latestDate.toString(),
                sources = listOf(source)
            )
            .mapNotNull { entity ->
                val date = parseDate(entity.recordedAt)
                if (date == null) null else HourlyStepsPredictionRow(date, entity.hour, entity.steps)
            }
        return PredictionInputPayloadBuilder.buildStepsPayload(rows, required)
    }

    suspend fun buildStatusJson(serviceAction: String): String {
        val weightCount = db.weightDao().getWeightCount()
        val heightCount = db.heightDao().getHeightCount()
        val latestStep = db.stepCountDao().getLatestHourlyStep(HEALTH_CONNECT_SOURCE)
        return JSONObject()
            .put("available", true)
            .put("service", serviceAction)
            .put("weightRecords", weightCount)
            .put("heightRecords", heightCount)
            .put("hasHealthConnectSteps", latestStep != null)
            .toString()
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val datePart = raw.trim().take(10)
        return runCatching { LocalDate.parse(datePart) }.getOrNull()
    }

    private fun unavailable(type: String, required: Int, count: Int, message: String): String =
        JSONObject()
            .put("type", type)
            .put("available", false)
            .put("required", required)
            .put("count", count)
            .put("message", message)
            .toString()

    companion object {
        const val DEFAULT_WEIGHT_SEQUENCE_LENGTH = 5
        const val DEFAULT_STEPS_WINDOW_HOURS = 48
        private const val HEALTH_CONNECT_SOURCE = "HEALTH_CONNECT"
        private const val MAX_WEIGHT_SEQUENCE_LENGTH = 30
        private const val MAX_STEPS_WINDOW_HOURS = 168
    }
}

package com.example.healthcollector.database

import android.util.Log
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.pow

data class StepsModelInput(
    val stepsWindow: FloatArray,
    val startHour: Int,
    val startDow: Int
)

data class WeightModelInput(
    val dates: FloatArray,
    val weights: FloatArray,
    val bmis: FloatArray
)

class ModelInputBuilder(private val db: AppDatabase) {

    companion object {
        private const val TAG = "ModelInputBuilder"
        private const val STEPS_WINDOW_SIZE = 48
        private const val WEIGHT_WINDOW_SIZE = 5
        private const val DEFAULT_HEIGHT_CM = 170f
        private const val DEFAULT_WEIGHT_KG = 70f
    }

    suspend fun buildStepsInput(source: String = "DEVICE"): StepsModelInput {
        val recentDates = db.stepCountDao().getRecentDates(source, 2)
        val today = LocalDate.now()

        val endDate = parseDate(recentDates.getOrNull(0)) ?: today
        val startDate = parseDate(recentDates.getOrNull(1)) ?: endDate.minusDays(1)

        val firstDaySteps = buildHourlySteps(startDate, source)
        val secondDaySteps = buildHourlySteps(endDate, source)

        val window = FloatArray(STEPS_WINDOW_SIZE)
        for (i in 0 until 24) {
            window[i] = firstDaySteps[i].toFloat()
            window[i + 24] = secondDaySteps[i].toFloat()
        }

        val startDow = toDowIndex(startDate)
        val windowText = window.joinToString(prefix = "[", postfix = "]")
        Log.d(TAG, "stepsWindow=$windowText")
        Log.d(TAG, "startHour=0 startDow=$startDow startDate=$startDate endDate=$endDate source=$source")
        return StepsModelInput(stepsWindow = window, startHour = 0, startDow = startDow)
    }

    suspend fun buildWeightInput(): WeightModelInput {
        val latestWeights = db.weightDao().getLatestWeights(WEIGHT_WINDOW_SIZE)
        val latestHeight = db.heightDao().getLatestHeight()
        val heightCm = latestHeight?.value?.toFloatOrNull()?.takeIf { it > 0f } ?: DEFAULT_HEIGHT_CM
        val heightM = heightCm / 100f

        val sorted = latestWeights
            .mapNotNull { weight ->
                val date = parseDate(weight.recordedAt)
                val value = weight.value.toFloatOrNull()
                if (date != null && value != null) date to value else null
            }
            .sortedBy { it.first }

        val dates = FloatArray(WEIGHT_WINDOW_SIZE)
        val weights = FloatArray(WEIGHT_WINDOW_SIZE)
        val bmis = FloatArray(WEIGHT_WINDOW_SIZE)

        if (sorted.isEmpty()) {
            val endDate = LocalDate.now()
            for (i in 0 until WEIGHT_WINDOW_SIZE) {
                val date = endDate.minusDays((WEIGHT_WINDOW_SIZE - 1 - i).toLong())
                val weight = DEFAULT_WEIGHT_KG
                dates[i] = date.toEpochDay().toFloat()
                weights[i] = weight
                bmis[i] = calcBmi(weight, heightM)
            }
            return WeightModelInput(dates, weights, bmis)
        }

        val trimmed = if (sorted.size >= WEIGHT_WINDOW_SIZE) {
            sorted.takeLast(WEIGHT_WINDOW_SIZE)
        } else {
            val paddingCount = WEIGHT_WINDOW_SIZE - sorted.size
            val padWeight = sorted.first().second
            val startDate = sorted.first().first.minusDays(paddingCount.toLong())
            val padded = mutableListOf<Pair<LocalDate, Float>>()
            for (i in 0 until paddingCount) {
                padded.add(startDate.plusDays(i.toLong()) to padWeight)
            }
            padded + sorted
        }

        trimmed.forEachIndexed { index, (date, weight) ->
            dates[index] = date.toEpochDay().toFloat()
            weights[index] = weight
            bmis[index] = calcBmi(weight, heightM)
        }

        val datesText = dates.joinToString(prefix = "[", postfix = "]")
        val weightsText = weights.joinToString(prefix = "[", postfix = "]")
        val bmisText = bmis.joinToString(prefix = "[", postfix = "]")
        Log.d(TAG, "dates=$datesText")
        Log.d(TAG, "weights=$weightsText")
        Log.d(TAG, "bmis=$bmisText")
        Log.d(TAG, "heightCm=$heightCm heightM=$heightM")

        return WeightModelInput(dates, weights, bmis)
    }

    private suspend fun buildHourlySteps(date: LocalDate, source: String): IntArray {
        val steps = IntArray(24)
        val rows = db.stepCountDao().getHourlyStepsForDate(date.toString(), source)
        for (row in rows) {
            if (row.hour in 0..23) {
                steps[row.hour] = row.steps
            }
        }
        return steps
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim()
        val datePart = if (value.length >= 10) value.substring(0, 10) else value
        return try {
            LocalDate.parse(datePart)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun toDowIndex(date: LocalDate): Int {
        val dow = date.dayOfWeek.value // 1=Mon .. 7=Sun
        return if (dow == 7) 0 else dow
    }

    private fun calcBmi(weightKg: Float, heightM: Float): Float {
        if (heightM <= 0f) return 0f
        return weightKg / heightM.pow(2)
    }
}

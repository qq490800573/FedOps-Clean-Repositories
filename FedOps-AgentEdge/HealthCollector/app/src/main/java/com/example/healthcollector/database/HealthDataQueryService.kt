package com.example.healthcollector.database

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

class HealthDataQueryService(private val db: AppDatabase) {

    companion object {
        const val TOOL_RECENT_MEDICAL_VISITS = "get_recent_medical_visits"
        const val TOOL_RECENT_PRESCRIPTIONS = "get_recent_prescriptions"
        const val TOOL_LATEST_CHECKUP_SUMMARY = "get_latest_checkup_summary"
        const val TOOL_LATEST_CHECKUP_DETAIL = "get_latest_checkup_detail"
        const val TOOL_STEPS_SUMMARY = "get_steps_summary"
        const val TOOL_WEIGHT_SUMMARY = "get_weight_summary"
        const val TOOL_SLEEP_SUMMARY = "get_sleep_summary"
        const val TOOL_ENVIRONMENT_SUMMARY = "get_environment_summary"

        private const val DEFAULT_LIMIT = 5
        private const val DEFAULT_DAYS = 7
        private const val MAX_LIMIT = 20
    }

    suspend fun query(toolName: String, paramsJson: String?): String {
        val params = parseParams(paramsJson)
        return when (toolName) {
            TOOL_RECENT_MEDICAL_VISITS -> buildRecentMedicalVisits(params)
            TOOL_RECENT_PRESCRIPTIONS -> buildRecentPrescriptions(params)
            TOOL_LATEST_CHECKUP_SUMMARY -> buildLatestCheckupSummary()
            TOOL_LATEST_CHECKUP_DETAIL -> buildLatestCheckupDetail()
            TOOL_STEPS_SUMMARY -> buildStepsSummary(params)
            TOOL_WEIGHT_SUMMARY -> buildWeightSummary(params)
            TOOL_SLEEP_SUMMARY -> buildSleepSummary(params)
            TOOL_ENVIRONMENT_SUMMARY -> buildEnvironmentSummary(params)
            else -> unavailable(toolName, "Unsupported health data tool").toString()
        }
    }

    private suspend fun buildRecentMedicalVisits(params: JSONObject): String {
        val limit = params.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val items = db.basicTreatDao().getPaged(limit, 0)
        if (items.isEmpty()) return unavailable(TOOL_RECENT_MEDICAL_VISITS, "No medical visit data").toString()
        val latest = items.first()
        return JSONObject()
            .put("tool", TOOL_RECENT_MEDICAL_VISITS)
            .put("available", true)
            .put(
                "summary",
                "理쒓렐 ${items.size}嫄?吏꾨즺 湲곕줉???덉뒿?덈떎. 媛??理쒓렐 吏꾨즺??${latest.recordedAt} ${latest.hospitalName} ${latest.department}?대ŉ, 吏덊솚紐낆? ${latest.diseaseName}?낅땲??"
            )
            .put("count", items.size)
            .put(
                "items",
                JSONArray().apply {
                    items.forEach { item ->
                        put(
                            JSONObject()
                                .put("recordedAt", item.recordedAt)
                                .put("hospitalName", item.hospitalName)
                                .put("department", item.department)
                                .put("diseaseName", item.diseaseName)
                                .put("treatType", item.treatType)
                                .put("visitDays", item.visitDays)
                        )
                    }
                }
            )
            .toString()
    }

    private suspend fun buildRecentPrescriptions(params: JSONObject): String {
        val limit = params.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val items = db.prescribeDrugDao().getPaged(limit, 0)
        if (items.isEmpty()) return unavailable(TOOL_RECENT_PRESCRIPTIONS, "No prescription data").toString()
        val latest = items.first()
        return JSONObject()
            .put("tool", TOOL_RECENT_PRESCRIPTIONS)
            .put("available", true)
            .put(
                "summary",
                "理쒓렐 ${items.size}嫄?泥섎갑 湲곕줉???덉뒿?덈떎. 媛??理쒓렐 泥섎갑? ${latest.recordedAt} ${latest.drugName}?대ŉ 珥??ъ빟?쇱닔??${latest.totalDosingDays}?쇱엯?덈떎."
            )
            .put("count", items.size)
            .put(
                "items",
                JSONArray().apply {
                    items.forEach { item ->
                        put(
                            JSONObject()
                                .put("recordedAt", item.recordedAt)
                                .put("drugName", item.drugName)
                                .put("ingredients", item.ingredients)
                                .put("hospitalName", item.hospitalName)
                                .put("totalDosingDays", item.totalDosingDays)
                                .put("dailyDosesNumber", item.dailyDosesNumber)
                        )
                    }
                }
            )
            .toString()
    }

    private suspend fun buildLatestCheckupSummary(): String {
        val item = db.healthCheckupDao().getLatest()
            ?: return unavailable(TOOL_LATEST_CHECKUP_SUMMARY, "No checkup summary data").toString()
        return JSONObject()
            .put("tool", TOOL_LATEST_CHECKUP_SUMMARY)
            .put("available", true)
            .put(
                "summary",
                "媛??理쒓렐 嫄닿컯寃吏꾩? ${item.recordedAt} ${item.organizationName}?먯꽌 諛쏆? ${item.checkupType}?대ŉ, ?붿빟? '${item.summary}' ?낅땲??"
            )
            .put(
                "latest",
                JSONObject()
                    .put("recordedAt", item.recordedAt)
                    .put("organizationName", item.organizationName)
                    .put("checkupType", item.checkupType)
                    .put("summary", item.summary)
            )
            .toString()
    }

    private suspend fun buildLatestCheckupDetail(): String {
        val item = db.healthCheckupDetailDao().getLatest()
            ?: return unavailable(TOOL_LATEST_CHECKUP_DETAIL, "No detailed checkup data").toString()
        val obesity = parseJson(item.obesityMeasurementJson)
        val diabetes = parseJson(item.diabetesJson)
        val hypertension = parseJson(item.hypertensionJson)
        return JSONObject()
            .put("tool", TOOL_LATEST_CHECKUP_DETAIL)
            .put("available", true)
            .put(
                "summary",
                "媛??理쒓렐 ?곸꽭 嫄닿컯寃吏꾩? ${item.recordedAt} ${item.hospitalName} 湲곕줉?낅땲?? 醫낇빀?됯???'${item.overallAssessment}' ?낅땲??"
            )
            .put(
                "latest",
                JSONObject()
                    .put("recordedAt", item.recordedAt)
                    .put("hospitalName", item.hospitalName)
                    .put("overallAssessment", item.overallAssessment)
                    .put(
                        "obesity",
                        JSONObject()
                            .put("height", obesity.optDouble("height"))
                            .put("weight", obesity.optDouble("weight"))
                            .put("bmi", obesity.optDouble("bmi"))
                            .put("bmiResult", obesity.optString("bmiResult"))
                    )
                    .put(
                        "diabetes",
                        JSONObject()
                            .put("fastingGlucose", diabetes.opt("fastingGlucose"))
                            .put("result", diabetes.optString("result"))
                            .put("judgement", diabetes.optString("judgement"))
                            .put("note", diabetes.optString("note"))
                    )
                    .put(
                        "hypertension",
                        JSONObject()
                            .put("result", hypertension.optString("result"))
                            .put("judgement", hypertension.optString("judgement"))
                    )
            )
            .toString()
    }

    private suspend fun buildStepsSummary(params: JSONObject): String {
        val days = params.optInt("days", DEFAULT_DAYS).coerceIn(1, 30)
        val dates = db.stepCountDao().getRecentDates("DEVICE", days)
        if (dates.isEmpty()) return unavailable(TOOL_STEPS_SUMMARY, "No steps data").toString()
        val dailyTotals = dates.map { date ->
            JSONObject()
                .put("date", date)
                .put("totalSteps", db.stepCountDao().getTotalStepsForDate(date, "DEVICE"))
        }
        val totals = dailyTotals.map { it.optInt("totalSteps") }
        val latest = dailyTotals.first()
        val average = totals.average()
        return JSONObject()
            .put("tool", TOOL_STEPS_SUMMARY)
            .put("available", true)
            .put(
                "summary",
                "理쒓렐 ${dailyTotals.size}??嫄몄쓬???됯퇏? ??${average.toInt()}蹂댁씠硫? 媛??理쒓렐 湲곕줉? ${latest.optString("date")} ${latest.optInt("totalSteps")}蹂댁엯?덈떎. 異붿꽭??${summarizeNumericTrend(totals)} ?낅땲??"
            )
            .put("daysCovered", dailyTotals.size)
            .put("latestDate", latest.optString("date"))
            .put("latestTotalSteps", latest.optInt("totalSteps"))
            .put("averageDailySteps", average)
            .put("trend", summarizeNumericTrend(totals))
            .put("dailyTotals", JSONArray(dailyTotals))
            .toString()
    }

    private suspend fun buildWeightSummary(params: JSONObject): String {
        val limit = params.optInt("limit", 8).coerceIn(1, MAX_LIMIT)
        val weights = db.weightDao().getLatestWeights(limit)
        if (weights.isEmpty()) return unavailable(TOOL_WEIGHT_SUMMARY, "No weight data").toString()
        val latest = weights.first()
        val heightCm = db.heightDao().getLatestHeight()?.value?.toDoubleOrNull()
        val values = weights.mapNotNull { it.value.toDoubleOrNull() }
        val latestWeight = latest.value.toDoubleOrNull() ?: 0.0
        val latestBmi = heightCm?.takeIf { it > 0.0 }?.let { latestWeight / ((it / 100.0) * (it / 100.0)) }
        return JSONObject()
            .put("tool", TOOL_WEIGHT_SUMMARY)
            .put("available", true)
            .put(
                "summary",
                "理쒓렐 泥댁쨷? ${formatDouble(latestWeight)}kg (${latest.recordedAt})?대ŉ, 理쒓렐 ${weights.size}???됯퇏? ${formatDouble(values.average())}kg ?낅땲?? 異붿꽭??${summarizeNumericTrend(values)} ?낅땲??"
            )
            .put("latestRecordedAt", latest.recordedAt)
            .put("latestWeightKg", latestWeight)
            .put("latestBmi", latestBmi)
            .put("averageWeightKg", values.average())
            .put("trend", summarizeNumericTrend(values))
            .put(
                "recentWeights",
                JSONArray().apply {
                    weights.forEach { item ->
                        put(
                            JSONObject()
                                .put("recordedAt", item.recordedAt)
                                .put("weightKg", item.value.toDoubleOrNull())
                        )
                    }
                }
            )
            .toString()
    }

    private suspend fun buildSleepSummary(params: JSONObject): String {
        val limit = params.optInt("days", DEFAULT_DAYS).coerceIn(1, MAX_LIMIT)
        val sleeps = db.sleepDao().getSleepsPaged(limit, 0)
        if (sleeps.isEmpty()) return unavailable(TOOL_SLEEP_SUMMARY, "No sleep data").toString()
        val recent = sleeps.map { sleep ->
            val durationHours = computeSleepHours(sleep.startAt, sleep.endAt)
            JSONObject()
                .put("startAt", sleep.startAt)
                .put("endAt", sleep.endAt)
                .put("durationHours", durationHours)
        }
        val latest = recent.first()
        val avgHours = recent.map { it.optDouble("durationHours", 0.0) }.average()
        return JSONObject()
            .put("tool", TOOL_SLEEP_SUMMARY)
            .put("available", true)
            .put(
                "summary",
                "理쒓렐 ${recent.size}???섎㈃ ?됯퇏? ??${formatDouble(avgHours)}?쒓컙?대ŉ, 媛??理쒓렐 ?섎㈃? ${latest.optString("startAt")}遺??${latest.optString("endAt")}源뚯? ${formatDouble(latest.optDouble("durationHours"))}?쒓컙?낅땲??"
            )
            .put("averageSleepHours", avgHours)
            .put(
                "latest",
                JSONObject()
                    .put("startAt", latest.optString("startAt"))
                    .put("endAt", latest.optString("endAt"))
                    .put("durationHours", latest.optDouble("durationHours"))
            )
            .put("recentSleeps", JSONArray(recent))
            .toString()
    }

    private suspend fun buildEnvironmentSummary(params: JSONObject): String {
        val limit = params.optInt("days", 3).coerceIn(1, MAX_LIMIT)
        val items = db.environmentDao().getPaged(limit, 0)
        if (items.isEmpty()) return unavailable(TOOL_ENVIRONMENT_SUMMARY, "No environment data").toString()
        val latest = items.first()
        return JSONObject()
            .put("tool", TOOL_ENVIRONMENT_SUMMARY)
            .put("available", true)
            .put(
                "summary",
                "媛??理쒓렐 ?섍꼍 湲곕줉? ${latest.recordedAt} ${latest.region1DepthName} ${latest.region2DepthName} ${latest.region3DepthName}?대ŉ, PM10 ${latest.pm10 ?: -1}, PM2.5 ${latest.pm25 ?: -1}, ?⑤룄 ${latest.temperature ?: 0.0}?? ?듬룄 ${latest.humidity ?: 0.0}% ?낅땲??"
            )
            .put(
                "latest",
                JSONObject()
                    .put("recordedAt", latest.recordedAt)
                    .put("location", "${latest.region1DepthName} ${latest.region2DepthName} ${latest.region3DepthName}")
                    .put("pm10", latest.pm10)
                    .put("pm25", latest.pm25)
                    .put("pm10Grade", latest.pm10Grade)
                    .put("pm25Grade", latest.pm25Grade)
                    .put("temperature", latest.temperature)
                    .put("humidity", latest.humidity)
            )
            .put(
                "recent",
                JSONArray().apply {
                    items.forEach { item ->
                        put(
                            JSONObject()
                                .put("recordedAt", item.recordedAt)
                                .put("location", "${item.region1DepthName} ${item.region2DepthName} ${item.region3DepthName}")
                                .put("pm10", item.pm10)
                                .put("pm25", item.pm25)
                                .put("temperature", item.temperature)
                                .put("humidity", item.humidity)
                        )
                    }
                }
            )
            .toString()
    }

    private fun unavailable(tool: String, message: String): JSONObject {
        return JSONObject()
            .put("tool", tool)
            .put("available", false)
            .put("summary", message)
    }

    private fun parseParams(paramsJson: String?): JSONObject {
        val trimmed = paramsJson.orEmpty().trim()
        return if (trimmed.startsWith("{")) runCatching { JSONObject(trimmed) }.getOrElse { JSONObject() } else JSONObject()
    }

    private fun parseJson(raw: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

    private fun summarizeNumericTrend(values: List<Number>): String {
        if (values.size < 2) return "?먮떒 ?대젮?"
        val doubles = values.map { it.toDouble() }
        val latest = doubles.first()
        val oldest = doubles.last()
        val diff = latest - oldest
        return when {
            abs(diff) < 0.5 -> "?덉젙"
            diff > 0 -> "?곸듅"
            else -> "?섎씫"
        }
    }

    private fun computeSleepHours(startAt: String, endAt: String): Double {
        val start = runCatching { LocalDateTime.parse(startAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME) }.getOrNull()
        val end = runCatching { LocalDateTime.parse(endAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME) }.getOrNull()
        if (start == null || end == null) return 0.0
        return Duration.between(start, end).toMinutes() / 60.0
    }

    private fun formatDouble(value: Double): String = String.format("%.2f", value)
}

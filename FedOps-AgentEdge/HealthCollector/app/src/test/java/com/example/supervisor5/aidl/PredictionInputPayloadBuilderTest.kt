package com.example.supervisor5.aidl

import com.example.healthcollector.aidl.HourlyStepsPredictionRow
import com.example.healthcollector.aidl.PredictionInputPayloadBuilder
import com.example.healthcollector.aidl.WeightPredictionRow
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictionInputPayloadBuilderTest {
    @Test
    fun buildsWeightPayloadFromLatestRows() {
        val rows = (0 until 6).map { index ->
            WeightPredictionRow(
                date = LocalDate.of(2026, 1, 1).plusDays(index.toLong()),
                weightKg = 70f + index,
                heightCm = 170f
            )
        }

        val json = JSONObject(PredictionInputPayloadBuilder.buildWeightPayload(rows, 5))

        assertTrue(json.getBoolean("available"))
        assertEquals(5, json.getInt("required"))
        assertEquals(5, json.getJSONArray("dates").length())
        assertEquals(71.0, json.getJSONArray("weights").getDouble(0), 0.001)
        assertTrue(json.getJSONArray("bmis").getDouble(0) > 0.0)
    }

    @Test
    fun returnsUnavailableWhenWeightRowsAreInsufficient() {
        val rows = listOf(
            WeightPredictionRow(LocalDate.of(2026, 1, 1), 70f, 170f)
        )

        val json = JSONObject(PredictionInputPayloadBuilder.buildWeightPayload(rows, 5))

        assertFalse(json.getBoolean("available"))
        assertEquals("weight", json.getString("type"))
        assertEquals(1, json.getInt("count"))
    }

    @Test
    fun buildsStepsWindowFromLatestHourAndFillsMissingHoursWithZero() {
        val rows = listOf(
            HourlyStepsPredictionRow(LocalDate.of(2026, 1, 1), 22, 100),
            HourlyStepsPredictionRow(LocalDate.of(2026, 1, 2), 0, 300)
        )

        val json = JSONObject(PredictionInputPayloadBuilder.buildStepsPayload(rows, 4))
        val window = json.getJSONArray("stepsWindow")

        assertTrue(json.getBoolean("available"))
        assertEquals(4, json.getInt("required"))
        assertEquals(21, json.getInt("startHour"))
        assertEquals(0.0, window.getDouble(0), 0.001)
        assertEquals(100.0, window.getDouble(1), 0.001)
        assertEquals(0.0, window.getDouble(2), 0.001)
        assertEquals(300.0, window.getDouble(3), 0.001)
    }
}

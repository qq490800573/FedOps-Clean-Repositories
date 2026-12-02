package com.example.healthcollector.health

import org.junit.Assert.assertEquals
import org.junit.Test

class HealthSyncModelsTest {
    @Test
    fun formatsSummary() {
        val summary = HealthSyncSummary(
            heightsInserted = 1,
            weightsInserted = 2,
            stepHoursInserted = 3,
            sleepsInserted = 4,
            additionalRecordsInserted = 5
        )

        assertEquals(
            "건강데이터 15건 동기화 완료",
            summary.toDisplayText()
        )
    }
}

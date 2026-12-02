package com.example.supervisor5.health

import com.example.healthcollector.health.HealthSyncRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthSyncRangePermissionTest {
    @Test
    fun recent30DaysDoesNotRequireHistoryPermission() {
        assertFalse(HealthSyncRange.RECENT_30_DAYS.requiresHistoryPermission)
    }

    @Test
    fun rangesLongerThan30DaysRequireHistoryPermission() {
        assertTrue(HealthSyncRange.RECENT_90_DAYS.requiresHistoryPermission)
        assertTrue(HealthSyncRange.RECENT_365_DAYS.requiresHistoryPermission)
    }

    @Test
    fun historyRangesUseUnsupportedDevicePermissionMessage() {
        assertEquals(
            "Health Connect 권한이 없거나 지원하지 않는 기기입니다.",
            HealthSyncRange.RECENT_90_DAYS.permissionBlockedMessage
        )
        assertEquals(
            "Health Connect 권한이 없거나 지원하지 않는 기기입니다.",
            HealthSyncRange.RECENT_365_DAYS.permissionBlockedMessage
        )
    }

    @Test
    fun recent30DaysUsesDefaultPermissionMessage() {
        assertEquals(
            "Health Connect 권한이 필요합니다",
            HealthSyncRange.RECENT_30_DAYS.permissionBlockedMessage
        )
    }
}

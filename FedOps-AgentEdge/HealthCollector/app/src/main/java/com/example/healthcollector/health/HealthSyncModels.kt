package com.example.healthcollector.health

enum class HealthSyncRange(
    val label: String,
    val days: Long
) {
    RECENT_30_DAYS("최근 30일", 30),
    RECENT_90_DAYS("최근 90일", 90),
    RECENT_365_DAYS("최근 1년", 365);

    val requiresHistoryPermission: Boolean
        get() = days > 30

    val permissionBlockedMessage: String
        get() = if (requiresHistoryPermission) {
            "Health Connect 권한이 없거나 지원하지 않는 기기입니다."
        } else {
            "Health Connect 권한이 필요합니다"
        }
}

data class HealthSyncSummary(
    val heightsInserted: Int = 0,
    val weightsInserted: Int = 0,
    val stepHoursInserted: Int = 0,
    val sleepsInserted: Int = 0,
    val additionalRecordsInserted: Int = 0
) {
    fun toDisplayText(): String {
        val total = heightsInserted + weightsInserted + stepHoursInserted + sleepsInserted + additionalRecordsInserted
        return "건강데이터 ${total}건 동기화 완료"
    }
}

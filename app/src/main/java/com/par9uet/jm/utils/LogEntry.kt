package com.par9uet.jm.utils

data class LogEntry(
    val timestampMillis: Long,
    val tag: String,
    val message: String,
    val level: String,
    val seq: Int,
) {
    /** ISO-8601，导出与排序用。 */
    val timestamp: String get() = formatIso(timestampMillis)

    /** 日志页展示用的短时间戳。 */
    val formatted: String get() = "[${formatClock(timestampMillis)}][$level][$tag] $message"
}

internal fun formatIso(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis)
        .atZone(java.time.ZoneId.systemDefault())
        .toOffsetDateTime()
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX"))

internal fun formatClock(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis)
        .atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))

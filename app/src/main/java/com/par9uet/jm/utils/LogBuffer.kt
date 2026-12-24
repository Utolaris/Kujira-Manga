package com.par9uet.jm.utils

/**
 * 内存日志环形缓冲。导出走 [LogExporter] 的结构化 JSON，不是纯文本拼接。
 */
object LogBuffer {
    private const val MAX_ENTRIES = 500
    private val entries = ArrayDeque<LogEntry>()
    private var nextSeq = 0

    @Synchronized
    fun append(tag: String, message: String, level: String = "D") {
        entries.addLast(
            LogEntry(
                timestampMillis = System.currentTimeMillis(),
                tag = tag,
                message = message,
                level = level,
                seq = nextSeq++,
            ),
        )
        while (entries.size > MAX_ENTRIES) {
            entries.removeFirst()
        }
    }

    @Synchronized
    fun appendError(tag: String, message: String) {
        append(tag, message, "E")
    }

    @Synchronized
    fun getLogs(): List<LogEntry> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        nextSeq = 0
    }
}

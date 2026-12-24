package com.par9uet.jm.diagnostics

import com.par9uet.jm.utils.LogBuffer
import com.par9uet.jm.utils.LogEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Export a fresh snapshot, not the last list sampled for display. */
internal class LogOperations(
    private val read: () -> List<LogEntry> = LogBuffer::getLogs,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val write: (List<LogEntry>) -> String,
) {
    fun snapshot(): List<LogEntry> = read()

    suspend fun export(): String? {
        val entries = snapshot()
        if (entries.isEmpty()) return null
        return withContext(io) { write(entries) }
    }
}

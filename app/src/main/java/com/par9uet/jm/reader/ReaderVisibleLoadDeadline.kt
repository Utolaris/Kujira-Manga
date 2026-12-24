package com.par9uet.jm.reader

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

internal suspend fun <T> withReaderVisibleLoadDeadline(
    timeoutMillis: Long,
    load: suspend () -> T,
): T = try {
    withTimeout(timeoutMillis.coerceAtLeast(1L)) { load() }
} catch (error: TimeoutCancellationException) {
    throw ReaderImageException("图片加载超时，请重试", error)
}

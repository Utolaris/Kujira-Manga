package com.par9uet.jm.reader

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

internal data class ReaderVisibleSourcePolicy(
    val urls: List<String>,
    val hedgeEnabled: Boolean,
    val hedgeDelayMillis: Long = HEALTHY_HEDGE_DELAY_MILLIS,
)

/**
 * Current-page loads try up to 4 ranked sources across CDN families.
 * High-latency networks keep hedging enabled with a wider delay instead of disabling failover;
 * single-slot devices stay sequential to avoid starving the sole network permit.
 */
internal fun readerVisibleSourcePolicy(
    orderedUrls: List<String>,
    fastestKnownLatencyMillis: Long?,
    singleNetworkSlot: Boolean = false,
): ReaderVisibleSourcePolicy {
    val urls = orderedUrls.distinct().take(MAX_VISIBLE_SOURCE_ATTEMPTS)
    val degraded = fastestKnownLatencyMillis != null &&
        fastestKnownLatencyMillis >= DEGRADED_HEDGE_LATENCY_MILLIS
    return ReaderVisibleSourcePolicy(
        urls = urls,
        hedgeEnabled = urls.size >= 2 && !singleNetworkSlot,
        hedgeDelayMillis = if (degraded) DEGRADED_HEDGE_DELAY_MILLIS else HEALTHY_HEDGE_DELAY_MILLIS,
    )
}

internal suspend fun <T> withReaderVisibleLoadDeadline(
    timeoutMillis: Long,
    load: suspend () -> T,
): T = try {
    withTimeout(timeoutMillis.coerceAtLeast(1L)) { load() }
} catch (error: TimeoutCancellationException) {
    throw ReaderImageException("图片加载超时，请重试", error)
}

internal const val MAX_VISIBLE_SOURCE_ATTEMPTS = 4
internal const val HEALTHY_HEDGE_DELAY_MILLIS = 100L
internal const val DEGRADED_HEDGE_DELAY_MILLIS = 400L
private const val DEGRADED_HEDGE_LATENCY_MILLIS = 450L

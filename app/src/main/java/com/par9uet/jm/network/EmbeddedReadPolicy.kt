package com.par9uet.jm.network

import com.par9uet.jm.core.network.TrafficPaused
import com.par9uet.jm.core.concurrent.sharedReadJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

private const val POLL_MS = 50L

private fun okhttp3.Call.checkActive() {
    if (isCanceled() || EmbeddedRequestControlScope.isStopped()) throw IOException("Canceled")
}

private inline fun <T> interruptible(block: () -> T): T = try {
    block()
} catch (interrupted: InterruptedException) {
    Thread.currentThread().interrupt()
    throw IOException("Interrupted", interrupted)
}

/** Retry transient GET/HEAD failures once on the already resolved URL. */
internal class IdempotentReadRetryInterceptor(
    private val maxRetries: Int = 1,
    private val backoffScheduleMs: LongArray = DEFAULT_BACKOFF_MS,
    private val jitterMaxMs: Long = DEFAULT_JITTER_MAX_MS,
    private val sleepFn: (Long) -> Unit = Thread::sleep,
    private val jitterProvider: (Long) -> Long = { bound ->
        if (bound <= 0L) 0L else java.util.concurrent.ThreadLocalRandom.current().nextLong(bound + 1L)
    },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        if (!isIdempotentReadMethod(originalRequest.method) || maxRetries <= 0 ||
            EmbeddedRequestControlScope.isControlled()
        ) {
            return chain.proceed(originalRequest)
        }
        var currentRequest = originalRequest
        var attempt = 0
        var lastError: IOException? = null
        while (attempt <= maxRetries) {
            if (chain.call().isCanceled() || EmbeddedRequestControlScope.isStopped()) {
                throw lastError ?: IOException("Canceled")
            }
            var forceFreshConnection = false
            try {
                val response = chain.proceed(currentRequest)
                if (
                    !shouldRetryStatus(response.code) ||
                    attempt == maxRetries ||
                    EmbeddedRequestControlScope.isStopped()
                ) {
                    return response
                }
                forceFreshConnection = response.code == HTTP_MISDIRECTED_REQUEST
                response.close()
            } catch (error: IOException) {
                if (
                    error is TrafficPaused || chain.call().isCanceled() ||
                    attempt == maxRetries ||
                    EmbeddedRequestControlScope.isStopped()
                ) {
                    throw error
                }
                lastError = error
            }

            if (forceFreshConnection) {
                currentRequest = currentRequest.newBuilder().header("Connection", "close").build()
            }
            val baseDelay = computeBackoffMs(attempt)
            if (baseDelay > 0L) {
                sleepCancellably(baseDelay, chain.call())
            }
            attempt++
        }
        throw lastError ?: IOException("Request failed after retries")
    }

    private fun computeBackoffMs(attempt: Int): Long {
        if (backoffScheduleMs.isEmpty()) return 0L
        val base = backoffScheduleMs[attempt.coerceAtMost(backoffScheduleMs.lastIndex)]
        val jitter = if (jitterMaxMs > 0L && base > 0L) jitterProvider(jitterMaxMs) else 0L
        return base + jitter
    }

    private fun sleepCancellably(totalMs: Long, call: okhttp3.Call) {
        var remaining = totalMs
        while (remaining > 0L) {
            call.checkActive()
            val slice = minOf(remaining, POLL_MS)
            interruptible { sleepFn(slice) }
            remaining -= slice
        }
    }

    companion object {
        private val DEFAULT_BACKOFF_MS = longArrayOf(300L)
        private const val DEFAULT_JITTER_MAX_MS = 120L

        private fun isIdempotentReadMethod(method: String): Boolean {
            return method.equals("GET", ignoreCase = true) ||
                method.equals("HEAD", ignoreCase = true)
        }

        private const val HTTP_MISDIRECTED_REQUEST = 421

        private fun shouldRetryStatus(code: Int): Boolean =
            code == HTTP_MISDIRECTED_REQUEST || code in 502..504
    }
}

/** 同步 SDK 读请求的可取消与截止时间上下文：用于超时取消时立即中断底层 OkHttp Call 并停止重试。 */
private class EmbeddedRequestCancelHandle {
    private val activeCall = AtomicReference<okhttp3.Call?>(null)
    private val cancelled = AtomicBoolean(false)

    fun isCancelled(): Boolean = cancelled.get()

    fun bindCall(call: okhttp3.Call) {
        activeCall.set(call)
        if (cancelled.get()) {
            runCatching { call.cancel() }
        }
    }

    fun cancel() {
        cancelled.set(true)
        activeCall.get()?.let { runCatching { it.cancel() } }
    }
}

internal object EmbeddedRequestControlScope : Interceptor {
    private data class Control(
        val cancelHandle: EmbeddedRequestCancelHandle,
        val deadlineNanos: Long,
    )

    private val current = ThreadLocal<Control?>()

    override fun intercept(chain: Interceptor.Chain): Response {
        if (isStopped()) throw IOException("Canceled")
        // Keep the call bound until the SDK finishes consuming the body, not just the headers.
        current.get()?.cancelHandle?.bindCall(chain.call())
        return chain.proceed(chain.request())
    }

    fun isControlled(): Boolean = current.get() != null

    fun isStopped(): Boolean {
        if (sharedReadJob.get()?.isActive == false) return true
        val control = current.get() ?: return false
        return control.cancelHandle.isCancelled() || System.nanoTime() - control.deadlineNanos >= 0
    }

    /** Cancel the active call without making the caller wait for blocking SDK or DNS code. */
    suspend fun <T> execute(budgetMs: Long, block: () -> T): T? = withTimeoutOrNull(budgetMs) {
        val control = Control(
            cancelHandle = EmbeddedRequestCancelHandle(),
            deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs),
        )
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { control.cancelHandle.cancel() }
            Dispatchers.IO.asExecutor().execute {
                if (continuation.isActive) {
                    continuation.resumeWith(runCatching { withControl(control, block) })
                }
            }
        }
    }

    private fun <T> withControl(control: Control, block: () -> T): T {
        val previous = current.get()
        current.set(control)
        return try {
            block()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }
}

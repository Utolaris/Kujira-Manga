package com.par9uet.jm.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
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

/**
 * 单域名 API 请求节流闸门：Lab 实测后端对同一域名并发 >= 2 或 0ms 紧贴连发会直接返回空体 HTTP 500，
 * 而单域名串行并保持 >= 150ms 间隔时成功率接近 100%。
 * 按 host 隔离锁，不同 API 域名之间互不阻塞，且等待期间持续响应取消与截止时间。
 */
internal class EmbeddedApiHostPacer(
    private val minGapMs: Long = DEFAULT_MIN_GAP_MS,
    private val nowNanos: () -> Long = System::nanoTime,
    private val sleepFn: (Long) -> Unit = Thread::sleep,
) {
    private class HostGate {
        val lock = java.util.concurrent.locks.ReentrantLock(true)
        var lastFinishedNanos: Long = 0L
    }

    private val gates = java.util.concurrent.ConcurrentHashMap<String, HostGate>()

    fun <T> withHostPermit(host: String, call: okhttp3.Call, block: () -> T): T {
        val gate = gates.computeIfAbsent(host.lowercase()) { HostGate() }
        while (true) {
            call.checkActive()
            val acquired = interruptible { gate.lock.tryLock(POLL_MS, TimeUnit.MILLISECONDS) }
            if (acquired) break
        }
        try {
            if (minGapMs > 0L && gate.lastFinishedNanos > 0L) {
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis((nowNanos() - gate.lastFinishedNanos).coerceAtLeast(0L))
                var remainingMs = minGapMs - elapsedMs
                while (remainingMs > 0L) {
                    call.checkActive()
                    val slice = minOf(remainingMs, POLL_MS)
                    interruptible { sleepFn(slice) }
                    val updatedElapsed = TimeUnit.NANOSECONDS.toMillis((nowNanos() - gate.lastFinishedNanos).coerceAtLeast(0L))
                    remainingMs = minGapMs - updatedElapsed
                }
            }
            call.checkActive()
            return block()
        } finally {
            gate.lastFinishedNanos = nowNanos()
            gate.lock.unlock()
        }
    }

    companion object {
        private const val DEFAULT_MIN_GAP_MS = 180L
    }
}

private val SESSION_READ_PATHS = setOf("/favorite", "/favorite_folder", "/watch_list")

/** 收藏和历史读请求只能切到能携带当前会话的线路，静态内容兜底池不参与。 */
internal fun readRetryDomains(url: HttpUrl, pinned: Set<String>, active: Collection<String>): Set<String> =
    if (url.encodedPath.trimEnd('/') in SESSION_READ_PATHS) pinned + active
    else contentApiDomains(pinned, active)

/**
 * 仅对幂等读请求（GET / HEAD）执行重试，绝不重放 POST / PUT / DELETE / PATCH 等写操作
 * （如收藏切换、发表评论、签到），避免响应丢失时把服务端状态来回翻转。
 *
 * 针对后端单域名突发限流返回空体 HTTP 500 的特征：
 * 1. 重试之间执行指数退避 + 随机抖动（默认 300ms -> 700ms -> 1400ms），避免 0ms 连发二次撞墙；
 * 2. 对无会话亲和性要求的公开读接口（如 /album、/forum），遇到 5xx / 网络失败时切到备用健康域名重试。
 */
internal class IdempotentReadRetryInterceptor(
    private val maxRetries: Int = 3,
    private val backoffScheduleMs: LongArray = DEFAULT_BACKOFF_MS,
    private val jitterMaxMs: Long = DEFAULT_JITTER_MAX_MS,
    private val alternateHostsProvider: (failedUrl: HttpUrl) -> List<String> = { emptyList() },
    private val sleepFn: (Long) -> Unit = Thread::sleep,
    private val jitterProvider: (Long) -> Long = { bound ->
        if (bound <= 0L) 0L else java.util.concurrent.ThreadLocalRandom.current().nextLong(bound + 1L)
    },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        if (!isIdempotentReadMethod(originalRequest.method) || maxRetries <= 0) {
            return chain.proceed(originalRequest)
        }
        var currentRequest = originalRequest
        val triedHosts = mutableSetOf(originalRequest.url.host.lowercase())
        var attempt = 0
        var lastError: IOException? = null
        while (attempt <= maxRetries) {
            if (chain.call().isCanceled() || EmbeddedRequestControlScope.isStopped()) {
                throw lastError ?: IOException("Canceled")
            }
            var shouldFailoverHost = false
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
                shouldFailoverHost = response.code == HTTP_MISDIRECTED_REQUEST || response.code in 500..599
                response.close()
            } catch (error: IOException) {
                if (
                    chain.call().isCanceled() ||
                    attempt == maxRetries ||
                    EmbeddedRequestControlScope.isStopped()
                ) {
                    throw error
                }
                lastError = error
                shouldFailoverHost = true
            }

            val nextHost = if (shouldFailoverHost && isFailoverEligibleRead(originalRequest)) {
                alternateHostsProvider(currentRequest.url)
                    .firstOrNull { it.lowercase() !in triedHosts }
            } else {
                null
            }
            if (nextHost != null || forceFreshConnection) {
                val builder = currentRequest.newBuilder().removeHeader("Host")
                if (nextHost != null) {
                    triedHosts.add(nextHost.lowercase())
                    builder.url(currentRequest.url.newBuilder().host(nextHost).build())
                }
                if (forceFreshConnection) {
                    builder.header("Connection", "close")
                }
                currentRequest = builder.build()
            }

            // 切到新域名仍保留轻量退避，留在同域名时按完整退避等待限流窗口恢复。
            val baseDelay = computeBackoffMs(attempt, switchedHost = nextHost != null)
            if (baseDelay > 0L) {
                sleepCancellably(baseDelay, chain.call())
            }
            attempt++
        }
        throw lastError ?: IOException("Request failed after retries")
    }

    private fun computeBackoffMs(attempt: Int, switchedHost: Boolean): Long {
        if (backoffScheduleMs.isEmpty()) return 0L
        val base = backoffScheduleMs[attempt.coerceAtMost(backoffScheduleMs.lastIndex)]
        val effectiveBase = if (switchedHost) minOf(base, SWITCH_HOST_MAX_BACKOFF_MS) else base
        val jitter = if (jitterMaxMs > 0L && effectiveBase > 0L) jitterProvider(jitterMaxMs) else 0L
        return effectiveBase + jitter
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
        private val DEFAULT_BACKOFF_MS = longArrayOf(300L, 700L, 1400L)
        private const val DEFAULT_JITTER_MAX_MS = 120L
        private const val SWITCH_HOST_MAX_BACKOFF_MS = 200L

        private val FAILOVER_READ_PATHS = setOf(
            "/album",
            "/forum",
            "/chapter",
            "/comic_read",
            "/search",
            "/promote",
            "/promote_list",
            "/latest",
            "/categories",
            "/categories/filter",
            "/week",
            "/week/filter",
            "/hot_tags",
            "/random_recommend",
            "/serialization",
            "/setting",
        ) + SESSION_READ_PATHS

        private fun isIdempotentReadMethod(method: String): Boolean {
            return method.equals("GET", ignoreCase = true) ||
                method.equals("HEAD", ignoreCase = true)
        }

        private fun isFailoverEligibleRead(request: Request): Boolean {
            if (!request.url.isHttps || !isIdempotentReadMethod(request.method)) return false
            val path = request.url.encodedPath.trimEnd('/')
            return path in FAILOVER_READ_PATHS
        }

        private const val HTTP_MISDIRECTED_REQUEST = 421

        private fun shouldRetryStatus(code: Int): Boolean =
            code == 403 || code == HTTP_MISDIRECTED_REQUEST || code in 500..599
    }
}

/** 同步 SDK 读请求的可取消与截止时间上下文：用于对冲/超时取消时立即中断底层 OkHttp Call 并停止重试。 */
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

    fun isStopped(): Boolean {
        val control = current.get() ?: return false
        return control.cancelHandle.isCancelled() || System.nanoTime() - control.deadlineNanos >= 0
    }

    /** Cancel the active call without making the race wait for blocking SDK or DNS code. */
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

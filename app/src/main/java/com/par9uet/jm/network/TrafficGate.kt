package com.par9uet.jm.network

import com.par9uet.jm.core.network.TrafficPaused
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.asContextElement
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

internal enum class TrafficPriority { INTERACTIVE, VISIBLE, NEXT, BACKGROUND }

private const val MAX_COOLDOWN_MS = 15 * 60_000L

private val maintenanceRead = ThreadLocal<Boolean>()
internal val backgroundApiRead = maintenanceRead.asContextElement(true)

internal val apiTraffic = TrafficGate(capacity = 1, gapMs = 200L) { request ->
    val path = request.url.encodedPath.trimEnd('/')
    when {
        request.method == "HEAD" || maintenanceRead.get() == true -> TrafficPriority.BACKGROUND
        request.method != "GET" || path in setOf("/login", "/chapter", "/comic_read") -> TrafficPriority.INTERACTIVE
        path in setOf("/favorite", "/favorite_folder", "/setting", "/notifications/unreadCount") ->
            TrafficPriority.BACKGROUND
        path == "/forum" || (request.url.queryParameter("page")?.toIntOrNull() ?: 1) > 1 -> TrafficPriority.NEXT
        else -> TrafficPriority.VISIBLE
    }
}

internal val imageTraffic = TrafficGate(capacity = 2, gapMs = 0L, imageRequests = true) { request ->
    if (request.method == "HEAD") TrafficPriority.BACKGROUND
    else request.tag(TrafficPriority::class.java) ?: TrafficPriority.VISIBLE
}

/** Three consecutive healthy responses undo one slowdown step. */
internal class TrafficPacing(normalGap: Long) {
    private val gaps = longArrayOf(normalGap, 500L, 1_000L, 2_000L)
    private var level = 0
    private var healthy = 0
    val gapMillis get() = gaps[level]
    val slowed get() = level > 0

    fun record(code: Int, paused: Boolean) {
        if (!paused && code in 300..399) return
        if (paused || code !in 200..299) healthy = 0
        when {
            paused -> level = maxOf(level, 2)
            code == 500 -> level = minOf(level + 1, gaps.lastIndex)
            code in 200..299 && slowed && ++healthy == 3 -> {
                level--
                healthy = 0
            }
        }
    }
}

private fun Long.afterMillis(duration: Long) =
    if (this > Long.MAX_VALUE - duration) Long.MAX_VALUE else this + duration

internal fun retryAfterMillis(value: String?, now: Long): Long? {
    val text = value?.trim() ?: return null
    text.toLongOrNull()?.let { return if (it >= 0) TimeUnit.SECONDS.toMillis(it).coerceAtMost(MAX_COOLDOWN_MS) else null }
    return runCatching {
        (ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now)
            .coerceIn(0L, MAX_COOLDOWN_MS)
    }.getOrNull()
}

/** One queue across clients and hosts. Only the synchronous OkHttp worker waits here.
 * The body may be consumed on another thread; never hold the lock during I/O. */
internal class TrafficGate(
    private val capacity: Int,
    gapMs: Long,
    private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val imageRequests: Boolean = false,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val priority: (Request) -> TrafficPriority,
) : Interceptor {
    private class Ticket(val priority: TrafficPriority)
    private val queue = mutableListOf<Ticket>()
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var active = 0
    private var backgroundActive = false
    private var nextStart = Long.MIN_VALUE
    private var pausedUntil = Long.MIN_VALUE
    private val pacing = TrafficPacing(gapMs)
    private var store: CooldownStore? = null
    private var restored = false

    fun installStore(value: CooldownStore) = lock.withLock {
        store = value
        restored = false
    }

    private fun pauseAt(now: Long): TrafficPaused? {
        if (!restored) {
            val wall = wallClock()
            val deadline = store?.deadlineMillis ?: 0L
            val remaining = (deadline - wall).coerceAtMost(MAX_COOLDOWN_MS)
            // Repair stale deadlines once, so restarting cannot renew a capped pause.
            if (deadline > wall.afterMillis(MAX_COOLDOWN_MS)) store?.deadlineMillis = wall.afterMillis(MAX_COOLDOWN_MS)
            if (remaining > 0) {
                pausedUntil = maxOf(pausedUntil, now.afterMillis(remaining))
                pacing.record(429, paused = true)
            }
            restored = true
        }
        return if (now < pausedUntil) TrafficPaused(pausedUntil - now) else null
    }

    fun currentPause(): TrafficPaused? = lock.withLock { pauseAt(clock()) }

    // Check before DNS/TLS but still let OkHttp serve a cached image. Network interception
    // below rechecks after queueing and covers redirects that bypass application interceptors.
    val cacheDuringPause = Interceptor { chain ->
        val pause = currentPause() ?: return@Interceptor chain.proceed(chain.request())
        val cached = chain.proceed(chain.request().newBuilder().cacheControl(okhttp3.CacheControl.FORCE_CACHE).build())
        if (cached.code == 504) {
            cached.close()
            throw pause
        }
        cached
    }

    private fun acquire(chain: Interceptor.Chain): Ticket = lock.withLock {
        val ticket = Ticket(priority(chain.request()))
        queue.add(ticket)
        try {
            while (true) {
                if (chain.call().isCanceled() || EmbeddedRequestControlScope.isStopped()) throw IOException("Canceled")
                val now = clock()
                pauseAt(now)?.let { throw it }
                val limit = if (pacing.slowed) 1 else capacity
                val background = ticket.priority == TrafficPriority.BACKGROUND
                if (active < limit && (!background || !backgroundActive) &&
                    now >= nextStart && queue.minBy { it.priority } === ticket
                ) {
                    if (background) backgroundActive = true
                    active++
                    break
                }
                // OkHttp cancellation does not interrupt a synchronous interceptor.
                val wait = if (now < nextStart) minOf(50L, nextStart - now) else 50L
                changed.await(wait, TimeUnit.MILLISECONDS)
            }
            ticket
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted", error)
        } finally {
            queue.remove(ticket)
            changed.signalAll()
        }
    }

    private fun observe(response: Response): TrafficPaused? = lock.withLock {
        val now = clock()
        val wall = wallClock()
        val retry = retryAfterMillis(response.header("Retry-After"), wall)
        val pause = when (response.code) {
            403 -> if (imageRequests && retry == null) 0L else maxOf(1_000L, retry ?: 60_000L)
            429 -> maxOf(1_000L, retry ?: 60_000L)
            503 -> retry ?: 0L
            else -> 0L
        }
        pacing.record(response.code, pause > 0)
        if (pause == 0L) return null
        val until = now.afterMillis(pause)
        if (until > pausedUntil) {
            pausedUntil = until
            store?.deadlineMillis = wall.afterMillis(pause)
            changed.signalAll()
        }
        TrafficPaused(pausedUntil - now)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val ticket = acquire(chain)
        val released = AtomicBoolean()
        fun release() {
            if (!released.compareAndSet(false, true)) return
            lock.withLock {
                active--
                if (ticket.priority == TrafficPriority.BACKGROUND) backgroundActive = false
                val now = clock()
                nextStart = now.afterMillis(pacing.gapMillis)
                changed.signalAll()
            }
        }
        try {
            val response = chain.proceed(chain.request())
            observe(response)?.let {
                response.close()
                throw it
            }
            val body = response.body
            if (body.contentLength() == 0L || chain.request().method == "HEAD") {
                release()
                return response
            }
            val source = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long = try {
                    super.read(sink, byteCount).also { if (it == -1L) release() }
                } catch (error: IOException) {
                    release()
                    throw error
                }
                override fun close() {
                    try { super.close() } finally { release() }
                }
            }.buffer()
            return response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = source
            }).build()
        } catch (error: Throwable) {
            release()
            throw error
        }
    }
}

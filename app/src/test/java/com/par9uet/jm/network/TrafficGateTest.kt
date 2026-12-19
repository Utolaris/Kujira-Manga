package com.par9uet.jm.network

import com.par9uet.jm.core.concurrent.SharedReads
import com.par9uet.jm.core.network.TrafficPaused
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class TrafficGateTest {
    private fun client(gate: TrafficGate, retry: String? = "7", status: () -> Int) = OkHttpClient.Builder()
        .addInterceptor(gate)
        .addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(status()).message("test").apply { if (retry != null) header("Retry-After", retry) }
                .body("payload".toResponseBody()).build()
        }.build()

    private fun OkHttpClient.get(host: String) =
        newCall(Request.Builder().url("https://$host/album").build()).execute()

    @Test fun holdsSlotUntilBodyClosesAndServesVisibleBeforeMaintenance() = runBlocking {
        val background = CountDownLatch(1)
        val visible = CountDownLatch(1)
        val gate = TrafficGate(1, 0) { request ->
            when (request.url.host) {
                "sync.test" -> TrafficPriority.BACKGROUND.also { background.countDown() }
                "initial.test" -> TrafficPriority.VISIBLE
                else -> TrafficPriority.INTERACTIVE.also { visible.countDown() }
            }
        }
        val order = mutableListOf<String>()
        val first = client(gate) { 200 }.get("initial.test")
        val sync = async(Dispatchers.IO) { client(gate) { order.add("sync"); 200 }.get("sync.test").close() }
        assertTrue(background.await(2, TimeUnit.SECONDS))
        val user = async(Dispatchers.IO) { client(gate) { order.add("user"); 200 }.get("read.test").close() }
        assertTrue(visible.await(2, TimeUnit.SECONDS))
        assertTrue(order.isEmpty())
        first.close()
        user.await()
        sync.await()
        assertEquals(listOf("user", "sync"), order)
    }

    @Test fun backgroundCannotTakeBothImageSlotsAndAbandonedReadLeavesQueue() = runBlocking {
        val queued = CountDownLatch(1)
        val gate = TrafficGate(2, 0) { request ->
            when (request.url.host) {
                "page.test" -> TrafficPriority.INTERACTIVE
                "queued.test" -> TrafficPriority.BACKGROUND.also { queued.countDown() }
                else -> TrafficPriority.BACKGROUND
            }
        }
        val sends = AtomicInteger()
        val http = client(gate) { sends.incrementAndGet(); 200 }
        val reads = SharedReads<String, Unit>()
        val first = http.get("download.test")
        try {
            val second = async(Dispatchers.IO) {
                reads.read("prefetch") { http.get("queued.test").close() }
            }
            assertTrue(queued.await(2, TimeUnit.SECONDS))
            http.get("page.test").close()
            second.cancelAndJoin()
        } finally {
            first.close()
        }
        http.get("download.test").close()
        assertEquals(3, sends.get())
    }

    @Test fun rateLimitStopsOtherClientsAndExpiresWithRetryAfter() {
        for (code in listOf(403, 429, 503)) {
            var now = 100L
            val gate = TrafficGate(1, 200, { now }) { TrafficPriority.VISIBLE }
            val sent = AtomicInteger()
            val client = client(gate) { if (sent.incrementAndGet() == 1) code else 200 }
            val pause = assertThrows(TrafficPaused::class.java) { client.get("first.test") }
            assertTrue(pause.message!!.contains("7 秒"))
            now += 6_999L
            assertThrows(TrafficPaused::class.java) { client.get("other.test") }
            assertEquals(1, sent.get())
            now++
            client.get("other.test").close()
            assertEquals(2, sent.get())
        }
        assertEquals(7000L, retryAfterMillis("Thu, 1 Jan 1970 00:00:07 GMT", 0))
    }

    @Test fun slowdownIsBoundedAndOnlyRecoversAfterConsecutiveSuccesses() {
        val pacing = TrafficPacing(200)
        fun record(code: Int): Long {
            pacing.record(code, paused = false)
            return pacing.gapMillis
        }
        assertEquals(listOf(500L, 1000L, 2000L, 2000L), List(4) { record(500) })
        repeat(2) { record(200) }
        record(502)
        for (gap in listOf(1000L, 500L, 200L)) {
            val before = pacing.gapMillis
            repeat(2) { assertEquals(before, record(200)) }
            assertEquals(gap, record(200))
        }
        assertFalse(pacing.slowed)
    }

    @Test fun capsLongHeadersAndRepairsPersistedDeadlinesAcrossRestarts() {
        assertEquals(900_000L, retryAfterMillis(Long.MAX_VALUE.toString(), 0))
        assertEquals(900_000L, retryAfterMillis("Thu, 1 Jan 1970 01:00:00 GMT", 0))
        var wall = 100L
        val store = object : CooldownStore { override var deadlineMillis = Long.MAX_VALUE }
        fun restart() = TrafficGate(1, 200, wallClock = { wall }) { TrafficPriority.VISIBLE }
            .also { it.installStore(store) }
        assertNotNull(restart().currentPause())
        assertEquals(900_100L, store.deadlineMillis)
        wall += 900_000L
        assertNull(restart().currentPause())
    }

    @Test fun redirectAndRevalidationDoNotBreakRecoveryOrCountAsSuccess() {
        val pacing = TrafficPacing(0)
        for (code in listOf(500, 200, 302, 200, 304)) pacing.record(code, paused = false)
        assertTrue(pacing.slowed)
        pacing.record(200, paused = false)
        assertFalse(pacing.slowed)
    }

    @Test fun imageForbiddenStaysLocalUnlessServerSignalsCooldown() {
        val gate = TrafficGate(2, 0, imageRequests = true) { TrafficPriority.VISIBLE }
        client(gate, null) { 403 }.get("one.test").use { assertEquals(403, it.code) }
        client(gate) { 200 }.get("two.test").close()
        assertThrows(TrafficPaused::class.java) { client(gate) { 403 }.get("one.test") }
        assertThrows(TrafficPaused::class.java) { client(gate) { error("sent") }.get("two.test") }
    }

    @Test fun restartRestoresOnlyRemainingTimeAndKeepsQueuesIndependent() {
        var wall = 10_000L
        val store = object : CooldownStore { override var deadlineMillis = 0L }
        fun restart() = TrafficGate(2, 0, { wall }, imageRequests = true, wallClock = { wall }) {
            TrafficPriority.VISIBLE
        }.also { it.installStore(store) }
        assertThrows(TrafficPaused::class.java) { client(restart(), null) { 429 }.get("cdn.test") }
        assertEquals(70_000L, store.deadlineMillis)
        wall += 57_001L
        val restored = restart()
        val error = assertThrows(TrafficPaused::class.java) { client(restored) { error("sent") }.get("cdn.test") }
        assertTrue(error.message!!.contains("3 秒"))
        client(TrafficGate(1, 200) { TrafficPriority.VISIBLE }) { 200 }.get("api.test").close()
        wall += 2_999L
        client(restored) { 200 }.get("cdn.test").close()
        assertNull(restart().currentPause())
    }

    @Test fun imageCooldownKeepsHttpCacheReadableWithoutMoreNetworkCalls() {
        val directory = kotlin.io.path.createTempDirectory().toFile()
        try {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse.Builder().addHeader("Cache-Control", "max-age=60").body("page").build())
                server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "60").build())
                server.enqueue(MockResponse.Builder().code(500).build())
                Cache(directory, 1024 * 1024L).use { cache ->
                    val gate = TrafficGate(2, 0, imageRequests = true) { TrafficPriority.VISIBLE }
                    val http = OkHttpClient.Builder()
                        .cache(cache)
                        .addInterceptor(gate.cacheDuringPause)
                        .addNetworkInterceptor(gate)
                        .build()
                    fun page(path: String) = http.newCall(Request.Builder().url(server.url(path)).build())
                        .execute().use { it.body.string() }
                    assertEquals("page", page("/cached"))
                    assertThrows(TrafficPaused::class.java) { page("/limit") }
                    assertEquals("page", page("/cached"))
                    assertThrows(TrafficPaused::class.java) { page("/uncached") }
                    assertEquals(2, server.requestCount)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}

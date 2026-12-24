package com.par9uet.jm.reader

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderRemoteFetcherTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { server -> runCatching { server.close() } }
    }

    @Test
    fun cancellationAtHeaderHandoffReleasesTheNetworkSlot() = runBlocking {
        val primary = server(MockResponse.Builder().body("PRIMARY").build())
        val held = AtomicInteger()
        lateinit var load: Job
        val fetcher = fetcher(object : ReaderRemoteObserver {
            override fun onResponseHeaders(
                url: String,
                elapsedMillis: Long,
                httpCode: Int,
            ) {
                load.cancel()
            }
        })
        load = async(start = CoroutineStart.LAZY) {
            fetcher.fetch(
                url = primary.url("/primary").toString(),
                acquirePermit = {
                    held.incrementAndGet()
                    ReaderNetworkPermit { held.decrementAndGet() }
                },
                shouldPreempt = { false },
            )
        }
        withTimeout(3_000L) { load.join() }
        assertTrue(load.isCancelled)
        assertEquals(0, held.get())
    }

    @Test
    fun failedGetDoesNotProbeOrTryAnotherHost() = runBlocking {
        val server = server(MockResponse.Builder().code(404).build())
        val result = fetcher().fetch(server.url("/missing").toString(), ::unboundedPermit) { false }
        assertTrue(result.isFailure)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(null, request.headers["X-Requested-With"])
        assertEquals(
            com.par9uet.jm.network.DeviceWebViewUserAgent.currentOrChromeFallback(),
            request.headers["User-Agent"],
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun backgroundPreemptionReleasesSlotForVisiblePage() = runBlocking {
        val background = server(
            MockResponse.Builder()
                .code(200)
                .body("x".repeat(256 * 1024))
                .throttleBody(1_024L, 100L, TimeUnit.MILLISECONDS)
                .build(),
        )
        val primary = server(
            MockResponse.Builder()
                .code(200)
                .headersDelay(600L, TimeUnit.MILLISECONDS)
                .body("PRIMARY")
                .build(),
        )
        val scheduler = ReaderNetworkScheduler(totalConcurrency = 2, initialBackgroundConcurrency = 1)
        val hasVisible = AtomicBoolean(false)
        val calls = ConcurrentHashMap<String, Call>()
        val filesCreated = AtomicInteger()
        val preempted = CompletableDeferred<Unit>()
        val fetcher = fetcher(
            observer = callCapturingObserver(calls),
            filesCreated = filesCreated,
        )
        val backgroundUrl = background.url("/media/photos/background.webp").toString()
        val backgroundJob = async(Dispatchers.Default) {
            try {
                fetcher.fetch(
                    url = backgroundUrl,
                    acquirePermit = {
                        scheduler.acquire(
                            isVisible = { false },
                            hasVisibleRequest = hasVisible::get,
                        )
                    },
                    shouldPreempt = hasVisible::get,
                )
            } catch (_: ReaderBackgroundPreempted) {
                preempted.complete(Unit)
            }
        }
        assertTrue(background.takeRequest(1L, TimeUnit.SECONDS) != null)
        withTimeout(1_000L) {
            while (filesCreated.get() < 1) delay(5L)
        }

        hasVisible.set(true)
        val result = withTimeout(3_000L) {
            fetcher.fetch(
                url = primary.url("/media/photos/visible.webp").toString(),
                acquirePermit = {
                    scheduler.acquire(
                        isVisible = { true },
                        hasVisibleRequest = hasVisible::get,
                    )
                },
                shouldPreempt = { false },
            )
        }

        assertEquals("PRIMARY", result.getOrThrow().file.readText())
        withTimeout(1_000L) { preempted.await() }
        backgroundJob.await()
        assertEquals(1, primary.requestCount)
        assertTrue(calls.getValue(backgroundUrl).isCanceled())
        assertEquals(2, filesCreated.get())
        assertEquals(1, temporaryFolder.root.listFiles().orEmpty().count { it.isFile })
    }

    @Test
    fun sourceRegistryDeduplicatesPrefetchVisibleAndDownloadConsumers() = runBlocking {
        val server = server(
            MockResponse.Builder()
                .code(200)
                .headersDelay(40L, TimeUnit.MILLISECONDS)
                .bodyDelay(200L, TimeUnit.MILLISECONDS)
                .body("SOURCE")
                .build(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tracker = ReaderVisibleRequestTracker()
        val registry = ReaderInFlightRegistry<String, File>(scope, visibleRequestTracker = tracker)
        val scheduler = ReaderNetworkScheduler(totalConcurrency = 2, initialBackgroundConcurrency = 1)
        val loaderCalls = AtomicInteger()
        val fetcher = fetcher()
        val url = server.url("/media/photos/shared.webp").toString()

        suspend fun load(priority: ReaderRequestPriority): File = registry.request("logical-source", priority) { handle ->
            loaderCalls.incrementAndGet()
            fetcher.fetch(
                url = url,
                acquirePermit = {
                    scheduler.acquire(
                        isVisible = { handle.isVisible },
                        hasVisibleRequest = { handle.hasVisibleRequest },
                    )
                },
                shouldPreempt = { !handle.isVisible && handle.hasVisibleRequest },
            ).getOrThrow().file
        }

        val prefetch = async(Dispatchers.Default) { load(ReaderRequestPriority.PREFETCH) }
        assertTrue(server.takeRequest(1L, TimeUnit.SECONDS) != null)
        val visible = async { load(ReaderRequestPriority.VISIBLE) }
        val download = async { load(ReaderRequestPriority.BACKGROUND) }

        val first = prefetch.await()
        assertSame(first, visible.await())
        assertSame(first, download.await())
        assertEquals(1, loaderCalls.get())
        assertEquals(1, server.requestCount)
        scope.cancel()
    }

    private fun server(response: MockResponse): MockWebServer = MockWebServer().also { server ->
        server.enqueue(response)
        server.start()
        servers += server
    }

    private fun fetcher(
        observer: ReaderRemoteObserver = object : ReaderRemoteObserver {},
        filesCreated: AtomicInteger = AtomicInteger(),
    ): ReaderRemoteFetcher = ReaderRemoteFetcher(
        client = OkHttpClient.Builder()
            .connectTimeout(2L, TimeUnit.SECONDS)
            .readTimeout(2L, TimeUnit.SECONDS)
            .callTimeout(3L, TimeUnit.SECONDS)
            .build(),
        createTemporary = {
            File(
                temporaryFolder.root,
                "source-${filesCreated.incrementAndGet()}.tmp",
            ).apply { createNewFile() }
        },
        discardTemporary = File::delete,
        validateTemporary = { file -> check(file.isFile && file.length() > 0L) },
        maxSourceBytes = 2L * 1024L * 1024L,
        readChunkBytes = 1_024,
        observer = observer,
    )

    private fun callCapturingObserver(calls: ConcurrentHashMap<String, Call>) =
        object : ReaderRemoteObserver {
            override fun onRequestStarted(
                url: String,
                call: Call,
            ) {
                calls[url] = call
            }
        }

    private suspend fun unboundedPermit(): ReaderNetworkPermit = ReaderNetworkPermit {}
}

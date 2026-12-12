package com.par9uet.jm.reader

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPipelineTest {
    @Test
    fun duplicateRequestsCollapseIntoOneLoadAndVisiblePromotesIt() {
        runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = ReaderInFlightRegistry<String, Int>(scope, cancellationGraceMillis = 10L)
        val calls = AtomicInteger()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()

        val prefetch = async {
            registry.request("page", ReaderRequestPriority.PREFETCH) {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                42
            }
        }
        started.await()
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            registry.request("page", ReaderRequestPriority.VISIBLE) { error("duplicate loader") }
        }

        assertEquals(ReaderRequestPriority.VISIBLE, registry.priority("page"))
        release.complete(Unit)
        assertEquals(42, prefetch.await())
        assertEquals(42, visible.await())
        assertEquals(1, calls.get())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun visibleRequestIsNotStarvedByBackgroundTask() {
        runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = ReaderInFlightRegistry<String, String>(scope)
        val promoted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()

        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val prefetch = async {
            registry.request("page", ReaderRequestPriority.PREFETCH) { handle ->
                entered.complete(Unit)
                handle.awaitVisible()
                promoted.complete(Unit)
                release.await()
                "ready"
            }
        }
        withTimeout(1_000L) { entered.await() }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            registry.request("page", ReaderRequestPriority.VISIBLE) { error("duplicate loader") }
        }

        withTimeout(1_000L) { promoted.await() }
        assertTrue(registry.isVisible("page"))
        release.complete(Unit)
        assertEquals("ready", visible.await())
        assertEquals("ready", prefetch.await())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun everyVisibleConsumerReleasesTheGlobalVisibleGate() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registry = ReaderInFlightRegistry<String, Int>(scope)
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            val prefetch = async {
                registry.request("page-a", ReaderRequestPriority.PREFETCH) { handle ->
                    entered.complete(Unit)
                    handle.awaitVisible()
                    release.await()
                    1
                }
            }
            withTimeout(1_000L) { entered.await() }
            val firstVisible = async(start = CoroutineStart.UNDISPATCHED) {
                registry.request("page-a", ReaderRequestPriority.VISIBLE) { error("duplicate loader") }
            }
            val secondVisible = async(start = CoroutineStart.UNDISPATCHED) {
                registry.request("page-a", ReaderRequestPriority.VISIBLE) { error("duplicate loader") }
            }
            release.complete(Unit)
            assertEquals(1, firstVisible.await())
            assertEquals(1, secondVisible.await())
            assertEquals(1, prefetch.await())

            withTimeout(1_000L) {
                assertEquals(2, registry.request("page-b", ReaderRequestPriority.PREFETCH) { handle ->
                    handle.awaitBackgroundTurn()
                    2
                })
            }
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun differentDecodeProfilesDoNotShareInFlightWork() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registry = ReaderInFlightRegistry<ReaderInFlightKey, Int>(scope)
            val calls = AtomicInteger()
            val highKey = ReaderInFlightKey(
                ReaderPageKey(1, 0, "page", 0, "1"),
                ReaderDecodeProfile.HIGH.cacheToken,
            )
            val lowKey = highKey.copy(profileToken = ReaderDecodeProfile.LOW.cacheToken)
            val high = async {
                registry.request(highKey, ReaderRequestPriority.VISIBLE) {
                    calls.incrementAndGet()
                    10
                }
            }
            val low = async {
                registry.request(lowKey, ReaderRequestPriority.BACKGROUND) {
                    calls.incrementAndGet()
                    20
                }
            }
            assertEquals(10, high.await())
            assertEquals(20, low.await())
            assertEquals(2, calls.get())
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun bulkCancellationKeepsSharedVisibleAndDownloadLeases() = runBlocking {
        val registry = ReaderInFlightRegistry<String, Int>(this)
        val leases = listOf("visible", "download", "old", "keep").map { key ->
            registry.acquire(key, ReaderRequestPriority.PREFETCH) { 1 }
        } + listOf(
            registry.acquire("visible", ReaderRequestPriority.VISIBLE) { error("duplicate load") },
            registry.acquire("download", ReaderRequestPriority.BACKGROUND) { error("duplicate load") },
        )
        try {
            assertEquals(1, registry.cancelPrefetchMatching { it != "keep" })
            assertFalse(registry.cancelPrefetch("old"))
            assertEquals(ReaderRequestPriority.PREFETCH, registry.priority("keep"))
            registry.cancelAllPrefetch()
            assertFalse(registry.cancelPrefetch("keep"))
            assertEquals(ReaderRequestPriority.VISIBLE, registry.priority("visible"))
            assertEquals(ReaderRequestPriority.BACKGROUND, registry.priority("download"))
        } finally {
            leases.forEach { it.release() }
        }
    }

    @Test
    fun prefetchCancellationDoesNotCancelBackgroundDownloadWork() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registry = ReaderInFlightRegistry<String, Int>(scope)
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val download = launch {
                registry.request("download", ReaderRequestPriority.BACKGROUND) {
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            started.await()
            assertFalse(registry.cancelPrefetch("download"))
            download.cancel()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun delayedCancellationKeepsARejoinedBackgroundConsumerAlive() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registry = ReaderInFlightRegistry<String, Int>(scope, cancellationGraceMillis = 120L)
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            val first = launch {
                registry.request("page", ReaderRequestPriority.BACKGROUND) {
                    started.complete(Unit)
                    release.await()
                    9
                }
            }
            started.await()
            first.cancel()
            delay(20L)
            val second = async {
                registry.request("page", ReaderRequestPriority.BACKGROUND) { error("duplicate loader") }
            }
            delay(160L)
            release.complete(Unit)
            assertEquals(9, second.await())
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun cancelledPrefetchCanRetryLater() {
        runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = ReaderInFlightRegistry<String, Int>(scope, cancellationGraceMillis = 10L)
        val calls = AtomicInteger()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val prefetch = launch {
            registry.request("page", ReaderRequestPriority.PREFETCH) {
                entered.complete(Unit)
                calls.incrementAndGet()
                awaitCancellation()
            }
        }
        withTimeout(1_000L) { entered.await() }
        assertTrue(registry.cancelPrefetch("page"))
        prefetch.join()

        assertEquals(7, registry.request("page", ReaderRequestPriority.VISIBLE) {
            calls.incrementAndGet()
            7
        })
        assertEquals(2, calls.get())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun failedPrefetchDoesNotPoisonTheNextVisibleLoad() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registry = ReaderInFlightRegistry<String, Int>(scope)
            val calls = AtomicInteger()
            val first = runCatching {
                registry.request("page", ReaderRequestPriority.PREFETCH) {
                    calls.incrementAndGet()
                    error("transient")
                }
            }
            assertTrue(first.isFailure)
            assertEquals(8, registry.request("page", ReaderRequestPriority.VISIBLE) {
                calls.incrementAndGet()
                8
            })
            assertEquals(2, calls.get())
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntry() {
        val cache = ReaderLruCache<String, String>(3L) { 1L }
        cache.put("a", "A")
        cache.put("b", "B")
        cache.put("c", "C")
        assertEquals("A", cache["a"])
        cache.put("d", "D")

        assertEquals(null, cache["b"])
        assertEquals("A", cache["a"])
        assertEquals("D", cache["d"])
    }

    @Test
    fun directionChangeUpdatesPrefetchOrder() {
        assertEquals(
            listOf(6, 7, 4, 3),
            readerPrefetchPlan(5, 10, 4, direction = 1, includeOpposite = true),
        )
        assertEquals(
            listOf(4, 3, 6, 7),
            readerPrefetchPlan(5, 10, 4, direction = -1, includeOpposite = true),
        )
        assertEquals(listOf(6, 7, 8, 9), readerPrefetchPlan(5, 10, 4, 1, false))
        assertEquals(
            listOf(13, 14, 9, 8),
            readerPrefetchPlan(
                currentPageIndex = 11,
                pageCount = 20,
                distance = 4,
                direction = 1,
                includeOpposite = true,
                visibleStart = 10,
                visibleEnd = 12,
            ),
        )
        assertEquals(
            listOf(9, 8, 13, 14),
            readerPrefetchPlan(
                currentPageIndex = 11,
                pageCount = 20,
                distance = 4,
                direction = -1,
                includeOpposite = true,
                visibleStart = 10,
                visibleEnd = 12,
            ),
        )
    }

    @Test
    fun cacheKeyIsStableAndIncludesScrambleIdentity() {
        val first = ReaderPageKey(123, 4, "https://example/page.webp?t=1", 456, "0")
        val same = ReaderPageKey(123, 4, "https://example/page.webp?t=1", 456, "0")
        val changed = first.copy(scrambleId = 457)

        assertEquals(first.stableIdentity(), same.stableIdentity())
        assertEquals(readerCacheKey(first, "source"), readerCacheKey(same, "source"))
        assertNotEquals(readerCacheKey(first, "source"), readerCacheKey(changed, "source"))
        assertNotEquals(readerCacheKey(first, "decoded", ReaderDecodeProfile.HIGH), readerCacheKey(first, "decoded", ReaderDecodeProfile.LOW))
    }

    @Test
    fun dynamicLimiterAppliesAChangedLimitToWaitingWork() {
        runBlocking {
            val limiter = ReaderDynamicLimiter(1)
            limiter.acquire()
            val acquired = kotlinx.coroutines.CompletableDeferred<Unit>()
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                limiter.withPermit {
                    acquired.complete(Unit)
                }
            }
            assertFalse(acquired.isCompleted)
            limiter.updateLimit(2)
            withTimeout(1_000L) { acquired.await() }
            limiter.release()
            waiter.join()
        }
    }

    @Test
    fun scrambleRangesPreserveHeightAndRemainder() {
        val ranges = scrambledSourceRanges(height = 10, segments = 3)
        assertEquals(listOf(ReaderSourceRange(6, 10), ReaderSourceRange(3, 6), ReaderSourceRange(0, 3)), ranges)
        assertEquals(10, ranges.sumOf(ReaderSourceRange::height))
        assertFalse(sourceRangesAreSequential(ranges, 10))
        assertTrue(sourceRangesAreSequential(ordinarySourceRanges(100, 100), 100))
    }

    @Test
    fun decodeBudgetKeepsAspectRatioAndDimensionsBounded() {
        val size = readerDecodedPageSize(2_000, 8_000, maxPixels = 4_000_000, maxWidth = 900)
        assertTrue(size.first <= 900)
        assertTrue(size.first.toLong() * size.second <= 4_000_000L)
        assertEquals(0.25f, size.first.toFloat() / size.second.toFloat(), 0.01f)
        assertEquals(4, readerRegionSampleSize(4_000, 8_000, maxPixels = 1_000_000))
        assertEquals(
            1,
            readerRegionSampleSize(
                3_000,
                10_000,
                maxPixels = ReaderDecodeProfile.DOWNLOAD.maxPixels,
                maxWidth = ReaderDecodeProfile.DOWNLOAD.maxWidth,
            ),
        )
        assertEquals(
            2,
            readerRegionSampleSize(
                3_000,
                10_000,
                maxPixels = ReaderDecodeProfile.HIGH.maxPixels,
                maxWidth = ReaderDecodeProfile.HIGH.maxWidth,
            ),
        )
    }

    @Test
    fun visiblePromotionPropagatesToLinkedSourceRegistryWithoutSelfPreemption() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tracker = ReaderVisibleRequestTracker()
        val pageRegistry = ReaderInFlightRegistry<String, String>(
            scope = scope,
            visibleRequestTracker = tracker,
        )
        val sourceRegistry = ReaderInFlightRegistry<String, String>(
            scope = scope,
            visibleRequestTracker = tracker,
        )
        val sourceEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val allowFinish = kotlinx.coroutines.CompletableDeferred<Unit>()

        val prefetch = async {
            pageRegistry.request("page", ReaderRequestPriority.PREFETCH) { pageHandle ->
                val lease = sourceRegistry.acquire(
                    key = "source",
                    priority = ReaderRequestPriority.PREFETCH,
                    parentHandle = pageHandle,
                ) { sourceHandle ->
                    sourceEntered.complete(Unit)
                    // Before propagation, promoting page made tracker.hasVisibleRequest=true while
                    // sourceHandle.isVisible stayed false, trapping this call in awaitBackgroundTurn.
                    withTimeout(1_000L) {
                        while (!sourceHandle.isVisible) delay(5L)
                    }
                    sourceHandle.awaitBackgroundTurn()
                    allowFinish.await()
                    "decoded-bytes"
                }
                try {
                    lease.value
                } finally {
                    lease.release()
                }
            }
        }

        withTimeout(1_000L) { sourceEntered.await() }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            pageRegistry.request("page", ReaderRequestPriority.VISIBLE) { error("duplicate loader") }
        }

        allowFinish.complete(Unit)
        assertEquals("decoded-bytes", withTimeout(1_000L) { visible.await() })
        assertEquals("decoded-bytes", withTimeout(1_000L) { prefetch.await() })
        assertEquals(0, tracker.count())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        Unit
    }

    @Test
    fun networkSchedulerPromotesAfterTotalAcquireWithoutDoubleRelease() = runBlocking {
        val scheduler = ReaderNetworkScheduler(
            totalConcurrency = 2,
            initialBackgroundConcurrency = 1,
        )
        var visibleChecks = 0
        val promotedPermit = scheduler.acquire(
            isVisible = {
                visibleChecks++
                visibleChecks >= 3
            },
            hasVisibleRequest = { false },
        )
        promotedPermit.close()

        // Both total slots must remain intact and acquirable after closing the promoted permit.
        val first = scheduler.acquire(isVisible = { true }, hasVisibleRequest = { true })
        val second = scheduler.acquire(isVisible = { true }, hasVisibleRequest = { true })
        first.close()
        second.close()
    }
}

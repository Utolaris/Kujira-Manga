package com.par9uet.jm.ui.glass

import com.par9uet.jm.network.ConnectionPoolEvictionDebouncer
import com.par9uet.jm.ui.screens.DetailEntryHeavyWorkThreshold
import com.par9uet.jm.ui.screens.shouldStartDetailHeavyWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceOptimizationsTest {

    @Test
    fun `GlassBackdropFreezeLeaseRegistry tracks nested leases and fires transitions cleanly`() {
        val events = mutableListOf<Boolean>()
        val registry = GlassBackdropFreezeLeaseRegistry { events += it }

        assertFalse(registry.isFrozen)
        val releaseA = registry.acquire()
        assertTrue(registry.isFrozen)
        val releaseB = registry.acquire()
        assertTrue(registry.isFrozen)
        assertEquals(listOf(true), events)

        // Releasing A while B is held keeps frozen; double-releasing A is a no-op.
        releaseA()
        releaseA()
        assertTrue(registry.isFrozen)
        assertEquals(listOf(true), events)

        // Releasing B unfreezes.
        releaseB()
        assertFalse(registry.isFrozen)
        assertEquals(listOf(true, false), events)
    }

    @Test
    fun `ConnectionPoolEvictionDebouncer ignores cold start and debounces rapid network switches`() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var cancelledCount = 0
        var evictCount = 0
        val debouncer = ConnectionPoolEvictionDebouncer(
            debounceMs = 500L,
            schedule = { delay, action ->
                scheduled += delay to action
                var cancelled = false
                {
                    if (!cancelled) {
                        cancelled = true
                        cancelledCount++
                    }
                }
            },
            onEvict = { evictCount++ },
        )

        // Cold start first available network does not evict.
        debouncer.onNetworkAvailable("net-1")
        assertEquals(0, scheduled.size)
        assertEquals(0, evictCount)

        // Same network callback does not evict.
        debouncer.onNetworkAvailable("net-1")
        assertEquals(0, scheduled.size)

        // Switching to net-2 then quickly to net-3 cancels first timer and evicts once.
        debouncer.onNetworkAvailable("net-2")
        debouncer.onNetworkAvailable("net-3")
        assertEquals(2, scheduled.size)
        assertEquals(1, cancelledCount)
        scheduled.last().second.invoke()
        assertEquals(1, evictCount)

        // Losing net-3 and reconnecting to net-3 triggers a fresh eviction.
        debouncer.onNetworkLost("net-3")
        debouncer.onNetworkAvailable("net-3")
        assertEquals(3, scheduled.size)
        scheduled.last().second.invoke()
        assertEquals(2, evictCount)
    }

    @Test
    fun `shouldStartDetailHeavyWork waits for 62 percent progress during cover flight`() {
        assertTrue(shouldStartDetailHeavyWork(coverProgress = null, coverInFlight = false))
        assertTrue(shouldStartDetailHeavyWork(coverProgress = 0f, coverInFlight = false))
        assertFalse(shouldStartDetailHeavyWork(coverProgress = 0.0f, coverInFlight = true))
        assertFalse(shouldStartDetailHeavyWork(coverProgress = 0.61f, coverInFlight = true))
        assertTrue(shouldStartDetailHeavyWork(coverProgress = DetailEntryHeavyWorkThreshold, coverInFlight = true))
        assertTrue(shouldStartDetailHeavyWork(coverProgress = 1.0f, coverInFlight = true))
    }
}

package com.par9uet.jm.core.concurrent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SharedReadsTest {
    @Test fun sharingSurvivesOneCancellationAndCachesOnlyFreshSuccesses() = runTest {
        var now = 0L
        val reads = SharedReads<String, Int>(30_000, { now }) { it > 0 }
        val ready = CompletableDeferred<Int>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { reads.read("A") { ready.await() } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { reads.read("A") { error("duplicate") } }
        first.cancelAndJoin()
        ready.complete(7)
        assertEquals(7, second.await())
        assertEquals(7, reads.read("A") { error("miss") })
        assertEquals(8, reads.read("B") { 8 })
        now = 30_000L
        assertEquals(-1, reads.read("A") { -1 })
        assertEquals(9, reads.read("A") { 9 })
    }
}

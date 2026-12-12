package com.par9uet.jm.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderConcurrencyPolicyTest {
    @Test
    fun hardwareLimitsAndDynamicBackgroundSlots() {
        fun check(lowRam: Boolean, memory: Int, decode: Int, network: Int, background: Int) {
            val policy = ReaderConcurrencyPolicy(lowRam, memory)
            assertEquals(decode, policy.decodeSlots)
            assertEquals(network, policy.networkSlots)
            assertEquals(1, policy.backgroundSlots(4))
            assertEquals(background, policy.backgroundSlots(5))
        }
        check(true, 768, 1, 1, 1)
        check(false, 383, 1, 1, 1)
        check(false, 384, 2, 2, 1)
        check(false, 511, 2, 2, 1)
        check(false, 512, 2, 3, 2)
    }

    @Test
    fun prefetchFillsFromRemainingSideAtEitherBoundary() {
        assertEquals(listOf(4, 3, 2, 1), readerPrefetchPlan(5, 6, 4, 1, true))
        assertEquals(listOf(1, 2, 3, 4), readerPrefetchPlan(0, 6, 4, -1, true))
        assertEquals(listOf(3, 4, 5, 1, 0), readerPrefetchPlan(2, 6, 5, 1, true))
        assertEquals(listOf(4, 5, 6, 7), readerPrefetchPlan(3, 8, 4, 1, true, 0, 3))
    }
}

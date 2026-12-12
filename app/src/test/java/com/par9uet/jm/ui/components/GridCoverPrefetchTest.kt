package com.par9uet.jm.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GridCoverPrefetchTest {
    @Test fun sixColumnsWarmOnlyTwoRowsInTheLastDirection() {
        assertEquals(60..71, coverPrefetchIndices(59, 6, 100, false))
        assertEquals(35 downTo 24, coverPrefetchIndices(36, 6, 100, true))
        assertEquals(1 downTo 0, coverPrefetchIndices(2, 6, 100, true))
        assertEquals(96..99, coverPrefetchIndices(95, 6, 100, false))
        assertTrue(coverPrefetchIndices(99, 6, 100, false).isEmpty())
        assertTrue(coverPrefetchIndices(0, 6, 100, true).isEmpty())
    }

    @Test fun denseCoverBucketsRoundUpWithoutUsingTheOldMinimum() {
        assertEquals(144, bucketCoverDimensionPx(138))
        assertEquals(192, bucketCoverDimensionPx(184))
        for (size in 1..1200) assertTrue(bucketCoverDimensionPx(size) >= size)
    }

    @Test fun gestureCancelsWorkAndSameSizeReplacementUsesNewIds() = runTest {
        val windows = MutableStateFlow<CoverPrefetchWindow?>(CoverPrefetchWindow(144, listOf(1, 2)))
        val started = mutableListOf<Int>()
        val cancelled = mutableListOf<Int>()
        backgroundScope.launch {
            windows.warmGridCovers { id, _ ->
                started += id
                if (id == 1) try { awaitCancellation() } finally { cancelled += id }
            }
        }
        advanceTimeBy(181)
        assertEquals(listOf(1), started)
        windows.value = null
        runCurrent()
        assertEquals(listOf(1), cancelled)
        windows.value = CoverPrefetchWindow(144, listOf(3, 4))
        advanceTimeBy(100)
        windows.value = CoverPrefetchWindow(144, listOf(5, 6))
        advanceTimeBy(179)
        assertEquals(listOf(1), started)
        advanceTimeBy(2)
        assertEquals(listOf(1, 5, 6), started)
    }
}

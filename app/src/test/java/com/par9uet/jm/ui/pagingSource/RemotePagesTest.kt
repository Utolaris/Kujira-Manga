package com.par9uet.jm.ui.pagingSource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemotePagesTest {
    private val pages = RemotePages<Int> { it }

    @Test
    fun shortPagesOnlyOverrideDeclaredTotalForSearch() {
        val items = listOf(1, 2)
        assertEquals(2, pages.page(1, items, 60).nextKey)
        assertNull(pages.page(1, items, 60, stopOnShortPage = true).nextKey)
        assertNull(pages.page(1, items, null).nextKey)
        assertNull(pages.page(1, emptyList(), 60).nextKey)
    }

    @Test
    fun filteringAndDuplicatesDoNotEndPaginationOrConsumeRetries() {
        val first = pages.page(1, List(20) { 1 }, null) { emptyList() }
        assertEquals(emptyList<Int>(), first.data)
        assertNull(first.prevKey)
        assertEquals(2, first.nextKey)
        repeat(2) {
            val second = pages.page(2, listOf(1, 2, 2, 3), 40)
            assertEquals(listOf(2, 3), second.data)
            assertEquals(1, second.prevKey)
            assertNull(second.nextKey)
        }
    }
}

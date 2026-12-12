package com.par9uet.jm.contentfilter

import com.par9uet.jm.data.models.Comic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BlockedTagsTest {
    @Test
    fun exactTermsAcrossAllMetadataAreTrimmedAndCaseInsensitive() {
        val base = Comic.create(1, "A", listOf("B"))
        val comics = listOf(
            base,
            base.copy(id = 2, tagList = listOf(" a ")),
            base.copy(id = 3, roleList = listOf("B")),
            base.copy(id = 4, workList = listOf("A")),
            base.copy(id = 5, tagList = listOf("a-longer-tag")),
        )
        val result = comics.filterBlockedTags(listOf(" A ", "a", "", " b"))
        assertEquals(listOf(1, 5), result.map { it.id })
        assertSame(comics, comics.filterBlockedTags(listOf(" ")))
    }
}

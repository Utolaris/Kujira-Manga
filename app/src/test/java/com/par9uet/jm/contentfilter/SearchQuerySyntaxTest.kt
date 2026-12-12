package com.par9uet.jm.contentfilter

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchQuerySyntaxTest {
    @Test
    fun parsesMultipleExcludedTags() {
        val syntax = parseSearchSyntax("artist +tag -a -b")

        assertEquals("artist +tag", syntax.editableContent)
        assertEquals(listOf("a", "b"), syntax.excludes)
    }

    @Test
    fun extractsEditableSearchContentWithoutExcludedTags() {
        val syntax = parseSearchSyntax(" artist+tag -a -A +tag  --b - + c ")
        assertEquals("artist +tag +tag c", syntax.editableContent)
        assertEquals(listOf("a", "b"), syntax.excludes)
    }

    @Test
    fun serializesAndDeserializesHiddenExcludedTags() {
        val serialized = serializeExcludedTags(listOf("a", "-b", "A"))

        assertEquals(listOf("a", "b"), deserializeExcludedTags(serialized))
    }
}

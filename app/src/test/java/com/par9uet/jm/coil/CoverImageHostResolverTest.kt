package com.par9uet.jm.coil

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class CoverImageHostResolverTest {
    private val resolver = CoverImageHostResolver(MutableStateFlow(0L)) { "a.example" }

    @Test fun selectedSourceKeepsPathAndQueryWithoutRewritingExternalImages() {
        val path = "/static/resources/images/article.png?v=2"
        assertEquals("https://a.example$path", resolver.articleUrl("https://cdn-msp3.jmapiproxy3.cc$path", null))
        val external = "https://external.example$path"
        assertEquals(external, resolver.articleUrl(external, null))
        assertNull(resolver.commentEmojiUrl("/media/photos/123/1.jpg"))
        assertEquals("https://a.example/media/emoji/0003.png", resolver.commentEmojiUrl("/media/emoji/0003.png"))
    }

    @Test fun comicCoversEmbeddedInArticlesReuseTheAppsLogicalCoverCache() {
        assertEquals("https://a.example/media/albums/123_3x4.jpg", resolver.coverUrl(123))
        assertEquals(jmCoverCacheKey(123), resolver.articleCacheKey(
            "https://cdn-msp3.jmapiproxy3.cc/media/albums/123_3x4.jpg?v=2", "a.example"))
        assertNotEquals(jmCoverCacheKey(124), jmCoverCacheKey(123))
        val external = "https://external.example/media/albums/123_3x4.jpg"
        assertEquals("jm-article-$external", resolver.articleCacheKey(external, "a.example"))
    }
}

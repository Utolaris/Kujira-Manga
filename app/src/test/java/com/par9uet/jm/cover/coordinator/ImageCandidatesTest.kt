package com.par9uet.jm.cover.coordinator

import com.par9uet.jm.coil.CoverImageHostResolver
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class ImageCandidatesTest {
    @Test fun failureEndsTheRequestWithoutSwitchingSource() {
        val resolver = CoverImageHostResolver(MutableStateFlow(0L)) { "a.example" }
        val cover = ImageCandidates.cover(resolver, 123)
        assertSame(cover, cover.failed(cover.url, RuntimeException(CancellationException())))
        assertSame(cover, cover.failed("https://old.example/image", UnknownHostException()))
        for (image in listOf(cover, ImageCandidates.emoji(resolver, "/media/emoji/0003.png"),
            ImageCandidates.article(resolver, "https://a.example/media/blogs/art.png", "a.example"))) {
            assertTrue(requireNotNull(image.url).startsWith("https://a.example/"))
            assertNull(image.failed(image.url, UnknownHostException()).url)
        }
        assertEquals(cover.url, ImageCandidates.cover(resolver, 123).url)
    }
}

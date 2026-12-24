package com.par9uet.jm.data.comic

import io.github.jukomu.jmcomic.api.model.JmImage
import org.junit.Assert.assertEquals
import org.junit.Test

class EmbeddedComicImageListTest {
    private val readImage = JmImage(
        "photo-1", "23", "001.jpg", "https://img.example/001.jpg", "?a=2", 0,
    )

    @Test
    fun `scramble and album ids prefer photo values and fall back to image values`() {
        val fromPhoto = buildComicPicListResponse(
            id = 99,
            photoAlbumId = "88",
            photoScrambleId = "17",
            images = listOf(readImage),
        )
        assertEquals(88, fromPhoto.__aId)
        assertEquals(17, fromPhoto.__scrambleId)

        val fromImage = buildComicPicListResponse(
            id = 99,
            photoAlbumId = null,
            photoScrambleId = null,
            images = listOf(readImage),
        )
        assertEquals(99, fromImage.__aId)
        assertEquals(23, fromImage.__scrambleId)
    }

    @Test
    fun `wrapped image urls are normalized without changing ordinary urls`() {
        assertEquals(
            "https://cdn.example/image.jpg",
            fixEmbeddedImageUrl("wrapper https://cdn.example/image.jpg"),
        )
        assertEquals(
            "https://cdn.example/image.jpg",
            fixEmbeddedImageUrl("https://cdn.example/image.jpg"),
        )
    }
}

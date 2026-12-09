package com.par9uet.jm.coil

import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JmImagePayloadTest {
    @get:Rule
    val temp = TemporaryFolder()

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun evictsAnEmptySharedCoverWhileKeepingAValidReplacement() {
        val disk = DiskCache.Builder().directory(temp.newFolder()).build()
        val key = jmCoverCacheKey(1215070)
        try {
            val stale = checkNotNull(disk.openEditor(key))
            disk.fileSystem.write(stale.metadata) { }
            disk.fileSystem.write(stale.data) { }
            stale.commit()
            val secondReader = checkNotNull(disk.openSnapshot(key))
            secondReader.use {
                assertFalse(disk.hasValidSharedCover(key))
                assertNull(disk.openSnapshot(key))
            }

            val replacement = checkNotNull(disk.openEditor(key))
            disk.fileSystem.write(replacement.metadata) { }
            disk.fileSystem.write(replacement.data) { write(png) }
            replacement.commit()
            assertTrue(disk.hasValidSharedCover(key))
        } finally {
            disk.clear()
        }
    }

    @Test
    fun acceptsMirrorImageAfterEmptyOrHtmlCoverResponses() {
        MockWebServer().use { broken ->
            MockWebServer().use { mirror ->
                broken.start()
                mirror.start()
                Cache(temp.newFolder(), 1024L * 1024).use { cache ->
                    val client = imageClient(cache)
                    val path = "/media/albums/1215070_3x4.jpg"
                    broken.enqueue(
                        MockResponse.Builder().addHeader("Cache-Control", "public, max-age=3600").build(),
                    )
                    broken.enqueue(
                        MockResponse.Builder().addHeader("Cache-Control", "public, max-age=3600")
                            .body("<html>error</html>").build(),
                    )
                    repeat(2) {
                        assertThrows(InvalidImagePayloadException::class.java) {
                            client.newCall(Request.Builder().url(broken.url(path)).build()).execute().close()
                        }
                    }
                    assertEquals(2, broken.requestCount)

                    mirror.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
                    client.newCall(Request.Builder().url(mirror.url(path)).build()).execute().use {
                        assertArrayEquals(png.toByteArray(), it.body.bytes())
                    }
                }
            }
        }
    }

    @Test
    fun validatesEmojiPngAndBlocksRedirectToAnotherOrigin() {
        MockWebServer().use { server ->
            MockWebServer().use { other ->
                server.start()
                other.start()
                val path = "/media/emoji/0003.png"
                val request = Request.Builder().url(server.url(path)).build()
                val client = imageClient()

                server.enqueue(
                    MockResponse.Builder().code(302).addHeader("Location", other.url(path)).build(),
                )
                assertThrows(InvalidImagePayloadException::class.java) { client.newCall(request).execute().close() }
                assertEquals(0, other.requestCount)

                server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
                client.newCall(request).execute().use {
                    assertArrayEquals(png.toByteArray(), it.body.bytes())
                }
            }
        }
    }

    private fun imageClient(cache: Cache? = null) = OkHttpClient.Builder()
        .cache(cache)
        .addInterceptor(validateJmImageResponse)
        .addNetworkInterceptor(restrictCommentEmojiRedirects)
        .addNetworkInterceptor(validateJmImageResponse)
        .build()

    private val png = checkNotNull(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNgYAAAAAMAASsJTYQAAAAASUVORK5CYII=".decodeBase64(),
    )
}

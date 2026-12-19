package com.par9uet.jm.data.comic

import com.par9uet.jm.data.comic.mapper.toComicDetailResponse
import com.par9uet.jm.data.comic.mapper.toComicListResponse
import com.par9uet.jm.data.comic.mapper.toContentListItem
import com.par9uet.jm.data.comic.mapper.toHomeListItem
import com.par9uet.jm.network.EmbeddedRequestControlScope
import io.github.jukomu.jmcomic.api.model.JmAlbum
import io.github.jukomu.jmcomic.api.model.JmAlbumMeta
import io.github.jukomu.jmcomic.api.model.JmCategoryMeta
import io.github.jukomu.jmcomic.api.model.JmPhotoMeta
import io.github.jukomu.jmcomic.api.model.JmSearchPage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedComicDataSourceContractTest {
    private val category = JmCategoryMeta("2", "分类")
    private val meta = JmAlbumMeta(
        "123", "漫画标题", listOf("作者"), listOf("标签"),
        "简介", "https://img.example/cover.jpg", category, null,
    )

    @Test
    fun `search and home mappings preserve ids text image and categories`() {
        val search = JmSearchPage(2, 1, 1, listOf(meta))

        val searchResponse = search.toComicListResponse("关键词")
        val content = searchResponse.content.single()
        val home = meta.toHomeListItem()

        assertEquals("关键词", searchResponse.search_query)
        assertEquals("123", content.id)
        assertEquals("漫画标题", content.name)
        assertEquals("简介", content.description)
        assertEquals("https://img.example/cover.jpg", content.image)
        assertEquals(category.id(), content.category.id)
        assertEquals(category.title(), home.category.title)
    }

    @Test
    fun `detail mapping preserves series related metadata and display counts`() {
        val album = JmAlbum(
            "123", "漫画标题", "简介", "7", "2026", 10, "1.2K", "3.4M", 9,
            "https://img.example/cover.jpg", category, category,
            listOf("作者"), listOf("作品"), listOf("角色"), listOf("标签"),
            listOf(meta), listOf(JmPhotoMeta("1", "第一章", 0)),
            "456", true, false, false, emptyList(), "12", "true",
        )

        val detail = album.toComicDetailResponse()

        assertEquals(123, detail.id)
        assertEquals("漫画标题", detail.name)
        assertEquals(1_200, detail.likes)
        assertEquals(3_400_000, detail.total_views)
        assertTrue(detail.is_favorite)
        assertEquals("456", detail.series_id)
        assertEquals("第一章", detail.series.single().name)
        assertEquals("123", detail.related_list.single().id)
    }

    @Test
    fun `content mapping uses empty defaults for absent categories`() {
        val withoutCategory = JmAlbumMeta(
            "99", "无分类", emptyList(), emptyList(), "", "", null, null,
        )

        val item = withoutCategory.toContentListItem()

        assertEquals("99", item.id)
        assertEquals("", item.author)
        assertEquals(null, item.category.id)
        assertEquals(null, item.category_sub.title)
    }

    @Test
    fun `resolveComicPicListWithBudget skips alternate when primary succeeds fast`() = runBlocking {
        val alternateCalls = AtomicInteger()
        val result = resolveComicPicListWithBudget(
            hasPreferredAlternate = false,
            totalBudgetMs = 2_000L,
            preferredTimeoutMs = 100L,
            primaryTimeoutMs = 500L,
            fetchAlternate = { _, _ ->
                alternateCalls.incrementAndGet()
                "alt"
            },
            fetchPrimary = { "primary" },
        )

        assertEquals("primary", result)
        assertEquals(0, alternateCalls.get())
    }

    @Test
    fun `resolveComicPicListWithBudget cancels slow primary before alternate starts`() = runBlocking {
        val primaryCancelled = AtomicBoolean(false)
        val primaryEntered = CompletableDeferred<Unit>()
        val result = resolveComicPicListWithBudget(
            hasPreferredAlternate = false,
            totalBudgetMs = 2_000L,
            preferredTimeoutMs = 50L,
            primaryTimeoutMs = 40L,
            fetchAlternate = { hosts, _ ->
                assertTrue(primaryCancelled.get())
                assertEquals(1, hosts)
                "alt-win"
            },
            fetchPrimary = {
                primaryEntered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    primaryCancelled.set(true)
                }
            },
        )

        assertTrue(primaryEntered.isCompleted)
        assertEquals("alt-win", result)
        assertTrue(primaryCancelled.get())
    }

    @Test
    fun `alternate wins and cancels the primary call while the SDK is still reading its body`() = runBlocking {
        val primaryReading = CompletableDeferred<Unit>()
        val primaryCancelled = CompletableDeferred<Unit>()
        val primaryExited = CompletableDeferred<Unit>()
        val releaseBody = CountDownLatch(1)
        val blockingBody = object : ResponseBody() {
            private val stream = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    primaryReading.complete(Unit)
                    check(releaseBody.await(10, TimeUnit.SECONDS))
                    return -1L
                }
                override fun close() = Unit
                override fun timeout(): Timeout = Timeout.NONE
            }.buffer()

            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source() = stream
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(EmbeddedRequestControlScope)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(blockingBody)
                    .build()
            }
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    primaryCancelled.complete(Unit)
                }
            })
            .build()
        val request = Request.Builder().url("https://example.com/chapter").build()
        try {
            val result = withTimeout(5_000L) {
                resolveComicPicListWithBudget(
                    hasPreferredAlternate = false,
                    totalBudgetMs = 20_000L,
                    preferredTimeoutMs = 50L,
                    primaryTimeoutMs = 500L,
                    fetchAlternate = { _, _ ->
                        primaryReading.await()
                        "alternate"
                    },
                    fetchPrimary = { budgetMs ->
                        EmbeddedRequestControlScope.execute(budgetMs) {
                            try {
                                client.newCall(request).execute().use { it.body.string() }
                            } finally {
                                primaryExited.complete(Unit)
                            }
                        }
                    },
                )
            }
            assertEquals("alternate", result)
            assertTrue(primaryCancelled.isCompleted)
            assertFalse(primaryExited.isCompleted)
        } finally {
            releaseBody.countDown()
        }
        withTimeout(5_000L) { primaryExited.await() }
    }

    @Test
    fun `resolveComicPicListWithBudget starts primary after short headstart if preferred alternate stalls`() = runBlocking {
        val preferredCancelled = AtomicBoolean(false)
        val result = resolveComicPicListWithBudget(
            hasPreferredAlternate = true,
            totalBudgetMs = 2_000L,
            preferredTimeoutMs = 40L,
            primaryTimeoutMs = 500L,
            fetchAlternate = { maxHosts, _ ->
                if (maxHosts == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        preferredCancelled.set(true)
                    }
                } else {
                    "other-alt"
                }
            },
            fetchPrimary = { remaining ->
                assertTrue(preferredCancelled.get())
                assertTrue(remaining in 1L..1_990L)
                "primary-fallback"
            },
        )

        assertEquals("primary-fallback", result)
        assertTrue(preferredCancelled.get())
    }
}

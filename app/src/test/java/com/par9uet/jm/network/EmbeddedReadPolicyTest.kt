package com.par9uet.jm.network

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class EmbeddedReadPolicyTest {
    @Test
    fun `IdempotentReadRetryInterceptor retries GET but never replays non-idempotent POST writes`() {
        val postAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val postClient = OkHttpClient.Builder()
            .addInterceptor(IdempotentReadRetryInterceptor(backoffScheduleMs = longArrayOf()))
            .addInterceptor {
                postAttempts.incrementAndGet()
                // Simulate server committed favorite toggle but response was lost on the wire.
                throw IOException("connection reset after server commit")
            }
            .build()
        val postReq = Request.Builder()
            .url("https://example.com/favorite")
            .post("aid=1".toRequestBody())
            .build()
        try {
            postClient.newCall(postReq).execute()
            org.junit.Assert.fail("Expected IOException")
        } catch (_: IOException) {
            // expected
        }
        assertEquals(1, postAttempts.get())

        val getAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val getClient = OkHttpClient.Builder()
            .addInterceptor(IdempotentReadRetryInterceptor(backoffScheduleMs = longArrayOf()))
            .addInterceptor { chain ->
                val n = getAttempts.incrementAndGet()
                if (n < 3) throw IOException("transient read error")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody())
                    .build()
            }
            .build()
        val getReq = Request.Builder().url("https://example.com/album").get().build()
        getClient.newCall(getReq).execute().use { response ->
            assertEquals(200, response.code)
        }
        assertEquals(3, getAttempts.get())
    }

    @Test
    fun `only shared sessions use the fallback pool even when no domains are pinned yet`() {
        val active = listOf("active.test")
        val candidate = contentApiDomains(null, active, "login.test")
        assertEquals(setOf("active.test", "login.test"), candidate)
        val shared = contentApiDomains(emptyList(), active)
        assertEquals("active.test", shared.first())
        assertEquals(true, shared.size > active.size)
    }

    @Test
    fun sessionReadsRetryOnlyOnHostsThatReceiveAuthHeaders() {
        val trusted = setOf("primary.test", "backup.test")
        val active = listOf("primary.test")
        fun candidates(path: String): Set<String> {
            val url = Request.Builder().url("https://primary.test$path").build().url
            return readRetryDomains(url, trusted, active)
        }
        for (path in listOf("/favorite", "/favorite_folder/?page=1", "/watch_list")) {
            assertEquals(trusted, candidates(path))
        }
        assertEquals(contentApiDomains(trusted, active), candidates("/chapter"))
    }

    @Test
    fun `status and path determine whether a retry can switch hosts`() {
        fun attempts(status: Int, path: String = "/album"): List<Request> {
            val seen = mutableListOf<Request>()
            val client = OkHttpClient.Builder()
                .addInterceptor(IdempotentReadRetryInterceptor(
                    backoffScheduleMs = longArrayOf(),
                    alternateHostsProvider = { listOf("backup.test") },
                ))
                .addInterceptor { chain ->
                    seen += chain.request()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (seen.size == 1) status else 200)
                        .message("test")
                        .body("ok".toResponseBody())
                        .build()
                }.build()
            val request = Request.Builder().url("https://active.test$path").build()
            client.newCall(request).execute().close()
            return seen
        }
        assertEquals(1, attempts(401).size)
        assertEquals("active.test", attempts(403)[1].url.host)
        assertEquals("active.test", attempts(500, "/login")[1].url.host)
        assertEquals("backup.test", attempts(500)[1].url.host)
        assertEquals("close", attempts(421)[1].header("Connection"))
    }

    @Test
    fun `host pacing is case insensitive and independent for distinct hosts`() {
        var clockMs = 1L
        val pacer = EmbeddedApiHostPacer(nowNanos = { clockMs * 1_000_000 }, sleepFn = { clockMs += it })
        val call = OkHttpClient().newCall(Request.Builder().url("https://active.test").build())
        pacer.withHostPermit("active.test", call) { clockMs += 25 }
        pacer.withHostPermit("backup.test", call) { assertEquals(26L, clockMs) }
        pacer.withHostPermit("ACTIVE.test", call) { assertEquals(206L, clockMs) }
    }
}

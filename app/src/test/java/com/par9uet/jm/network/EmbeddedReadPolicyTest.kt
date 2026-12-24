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
                if (n < 2) throw IOException("transient read error")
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
        assertEquals(2, getAttempts.get())
    }

    @Test
    fun transientFailuresRetryOnlyOnTheOriginalHost() {
        fun attempts(status: Int, path: String = "/album"): List<Request> {
            val seen = mutableListOf<Request>()
            val client = OkHttpClient.Builder()
                .addInterceptor(IdempotentReadRetryInterceptor(
                    backoffScheduleMs = longArrayOf(),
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
        for (status in listOf(403, 429, 500)) assertEquals(1, attempts(status).size)
        assertEquals("active.test", attempts(502, "/login")[1].url.host)
        for (path in listOf("/album", "/forum", "/favorite", "/watch_list", "/chapter", "/promote")) {
            for (status in listOf(421, 502, 503, 504)) {
                assertEquals(listOf("active.test", "active.test"), attempts(status, path).map { it.url.host })
            }
        }
        assertEquals("close", attempts(421)[1].header("Connection"))
    }
}

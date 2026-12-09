package com.par9uet.jm.network

import com.par9uet.jm.core.network.OfficialApiSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class EmbeddedComicReadFallbackTest {

    @Test
    fun `orderAlternateContentDomains excludes failed host and line 5 while prioritizing preferred host`() {
        val ordered = orderAlternateContentDomains(
            candidates = listOf(
                "www.cdnutc.club",
                "www.cdnutc.cc",
                "www.cdngwc.net",
                "www.cdngwc.club",
                "www.cdnutc.me",
            ),
            failedHost = "www.cdnutc.cc",
            preferredHost = "www.cdngwc.net",
        )

        assertEquals(
            listOf("www.cdngwc.net", "www.cdnutc.club", "www.cdngwc.club"),
            ordered,
        )
    }

    @Test
    fun `parseComicReadPayload supports object image entries and rejects empty images`() {
        val populated = parseComicReadPayload(
            host = "www.cdngwc.net",
            requestedId = "1067066",
            decodedJson = """
                {
                  "id": "1067066",
                  "scramble_id": "220980",
                  "images": [
                    {"page": 1, "image": "https://cdn-msp2.jmapiproxy1.cc/media/photos/1067066/00001.webp?t=1"},
                    {"page": 2, "image": "00002.webp"}
                  ]
                }
            """.trimIndent(),
        )

        assertNotNull(populated)
        assertEquals("www.cdngwc.net", populated!!.host)
        assertEquals("220980", populated.scrambleId)
        assertEquals(2, populated.images.size)
        assertEquals(
            "https://cdn-msp2.jmapiproxy1.cc/media/photos/1067066/00001.webp?t=1",
            populated.images[0].getDownloadUrl(),
        )
        assertEquals(true, populated.images[1].getDownloadUrl().endsWith("/media/photos/1067066/00002.webp"))

        val empty = parseComicReadPayload(
            host = "www.cdnutc.cc",
            requestedId = "1067066",
            decodedJson = """{"id":1067066,"scramble_id":"220980","total_page":0,"images":[]}""",
        )
        assertNull(empty)
    }

    @Test
    fun `decryptComicReadEnvelope supports both primary and fallback salts`() {
        val ts = "1796029070"
        val plain = """{"id":"1067066","scramble_id":"220980","images":["00001.webp"]}"""

        val primaryEnvelope = """{"code":200,"data":"${encryptAesEcb(plain, ts, OfficialApiSignature.SECRET)}"}"""
        assertEquals(plain, decryptComicReadEnvelope(primaryEnvelope, ts))

        val fallbackEnvelope = """{"code":200,"data":"${encryptAesEcb(plain, ts, OfficialApiSignature.FALLBACK_SECRET)}"}"""
        assertEquals(plain, decryptComicReadEnvelope(fallbackEnvelope, ts))

        val errorEnvelope = """{"code":500,"data":""}"""
        assertNull(decryptComicReadEnvelope(errorEnvelope, ts))
    }

    @Test
    fun `parseComicReadPayload rejects partial page list when any entry has blank or missing image`() {
        val blankEntry = parseComicReadPayload(
            host = "www.cdngwc.net",
            requestedId = "1067066",
            decodedJson = """
                {
                  "id": "1067066",
                  "scramble_id": "220980",
                  "images": [
                    {"page": 1, "image": "00001.webp"},
                    {"page": 2, "image": ""},
                    {"page": 3, "image": "00003.webp"}
                  ]
                }
            """.trimIndent(),
        )
        assertNull(blankEntry)

        val missingImageKey = parseComicReadPayload(
            host = "www.cdngwc.net",
            requestedId = "1067066",
            decodedJson = """
                {
                  "id": "1067066",
                  "scramble_id": "220980",
                  "images": [
                    {"page": 1, "image": "00001.webp"},
                    {"page": 2}
                  ]
                }
            """.trimIndent(),
        )
        assertNull(missingImageKey)

        val skippedPageWithTotal = parseComicReadPayload(
            host = "www.cdngwc.net",
            requestedId = "1067066",
            decodedJson = """
                {
                  "id": "1067066",
                  "scramble_id": "220980",
                  "total_page": 3,
                  "images": [
                    {"page": 1, "image": "00001.webp"},
                    {"page": 3, "image": "00003.webp"}
                  ]
                }
            """.trimIndent(),
        )
        assertNull(skippedPageWithTotal)

        val duplicatePageNumber = parseComicReadPayload(
            host = "www.cdngwc.net",
            requestedId = "1067066",
            decodedJson = """
                {
                  "id": "1067066",
                  "scramble_id": "220980",
                  "total_page": 2,
                  "images": [
                    {"page": 1, "image": "00001.webp"},
                    {"page": 1, "image": "00002.webp"}
                  ]
                }
            """.trimIndent(),
        )
        assertNull(duplicatePageNumber)
    }

    @Test
    fun `orderAlternateContentDomains skips already tried excludedHosts`() {
        val ordered = orderAlternateContentDomains(
            candidates = listOf("www.cdnutc.club", "www.cdngwc.net", "www.cdngwc.club"),
            failedHost = "www.cdnutc.cc",
            preferredHost = "www.cdngwc.net",
            excludedHosts = setOf("www.cdngwc.net"),
        )
        assertEquals(listOf("www.cdnutc.club", "www.cdngwc.club"), ordered)
    }

    @Test
    fun `SessionBoundContentRoutingState rejects stale session publishes and updates atomically`() {
        val generation = java.util.concurrent.atomic.AtomicLong(1L)
        val routing = SessionBoundContentRoutingState { generation.get() }

        assertEquals(true, routing.publishIfCurrent(1L, "www.cdngwc.net", "www.cdnutc.cc"))
        assertEquals("www.cdngwc.net", routing.preferredHostOrNull())
        assertEquals(true, routing.hasPreferredFor("www.cdnutc.cc"))

        // Logout advances generation and clears state; late response from generation 1 must be ignored.
        generation.incrementAndGet()
        routing.clear()
        assertEquals(false, routing.publishIfCurrent(1L, "www.cdngwc.net", "www.cdnutc.cc"))
        assertNull(routing.preferredHostOrNull())
        assertEquals(false, routing.hasPreferredFor("www.cdnutc.cc"))
    }

    @Test
    fun `IdempotentReadRetryInterceptor retries GET but never replays non-idempotent POST writes`() {
        val postAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val postClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor(IdempotentReadRetryInterceptor(maxRetries = 3))
            .addInterceptor {
                postAttempts.incrementAndGet()
                // Simulate server committed favorite toggle but response was lost on the wire.
                throw java.io.IOException("connection reset after server commit")
            }
            .build()
        val postReq = okhttp3.Request.Builder()
            .url("https://example.com/favorite")
            .post(okhttp3.RequestBody.create(null, "aid=1"))
            .build()
        try {
            postClient.newCall(postReq).execute()
            org.junit.Assert.fail("Expected IOException")
        } catch (_: java.io.IOException) {
            // expected
        }
        assertEquals(1, postAttempts.get())

        val getAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val getClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor(IdempotentReadRetryInterceptor(maxRetries = 3))
            .addInterceptor { chain ->
                val n = getAttempts.incrementAndGet()
                if (n < 3) throw java.io.IOException("transient read error")
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, "ok"))
                    .build()
            }
            .build()
        val getReq = okhttp3.Request.Builder().url("https://example.com/album").get().build()
        getClient.newCall(getReq).execute().use { response ->
            assertEquals(200, response.code)
        }
        assertEquals(3, getAttempts.get())
    }

    private fun encryptAesEcb(plain: String, timestamp: String, secret: String): String {
        val md5 = MessageDigest.getInstance("MD5")
            .digest((timestamp + secret).toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val key = SecretKeySpec(md5.toByteArray(StandardCharsets.UTF_8), "AES")
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8)))
    }
}

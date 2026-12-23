package com.par9uet.jm.network

import com.google.gson.JsonParser
import com.par9uet.jm.core.network.OfficialApiSignature
import com.par9uet.jm.core.network.encryptOfficialResponse
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedOfficialApiRequestTest {
    private val domains = listOf("api.example")

    @Test fun `SDK login uses official signature and multipart body with process-fixed timestamp`() {
        val original = Request.Builder().url("https://api.example/login")
            .header("tokenparam", "1700000000,2.0.20")
            .header("token", "old-sdk-token")
            .post(FormBody.Builder().add("username", "alice").add("password", "secret").build())
            .build()

        val aligned = original.withOfficialApiRequest(domains)

        val fixedTs = OfficialApiSignature.processTimestamp
        assertEquals("$fixedTs,2.1.14", aligned.header("Tokenparam"))
        assertEquals(OfficialApiSignature.token(fixedTs), aligned.header("Token"))
        assertEquals("com.a7m3p9xv.t6qk2z8.app", aligned.header("X-Requested-With"))
        assertEquals(1, aligned.headers("Tokenparam").size)
        assertEquals(1, aligned.headers("Token").size)
        assertEquals(1, aligned.headers("X-Requested-With").size)
        assertEquals(MultipartBody.FORM, (aligned.body as MultipartBody).type)
        val body = Buffer().also { aligned.body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("name=\"username\"\r\n\r\nalice"))
        assertTrue(body.contains("name=\"password\"\r\n\r\nsecret"))
        assertTrue(original.body is FormBody)
    }

    @Test fun `JSON post stays JSON while token headers align`() {
        val json = "{\"tags\":[\"a\"]}".toRequestBody("application/json".toMediaType())
        val original = Request.Builder().url("https://api.example/tag_block")
            .header("tokenparam", "1700000000,2.0.20")
            .post(json).build()

        val aligned = original.withOfficialApiRequest(domains, timestamp = "1700000000")

        assertSame(json, aligned.body)
        assertEquals(OfficialApiSignature.token("1700000000"), aligned.header("Token"))
        assertEquals("com.a7m3p9xv.t6qk2z8.app", aligned.header("X-Requested-With"))
    }

    @Test fun `reencryptOfficialResponseForSdk supports both salts and preserves non-encrypted payloads`() {
        val fixedTs = "1700000000"
        val sdkTs = "1700001234"
        val plain = """{"id":"42","name":"ok"}"""
        val request = Request.Builder().url("https://api.example/album").get().build()

        for (secret in listOf(OfficialApiSignature.SECRET, OfficialApiSignature.FALLBACK_SECRET)) {
            val encoded = encryptOfficialResponse(plain, fixedTs, secret)
            val response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"code":200,"data":"$encoded"}""".toResponseBody("application/json".toMediaType()))
                .build()

            val bridged = response.reencryptOfficialResponseForSdk(sdkTs, fixedTs)
            val envelope = JsonParser.parseString(bridged.body.string()).asJsonObject
            val decoded = JmCryptoTool.decryptApiResponse(
                envelope.get("data").asString,
                sdkTs,
                OfficialApiSignature.SECRET,
            )
            assertEquals(plain, decoded)
        }

        val matchingTs = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("""{"code":200,"data":"unchanged"}""".toResponseBody("application/json".toMediaType()))
            .build()
        assertSame(matchingTs, matchingTs.reencryptOfficialResponseForSdk(fixedTs, fixedTs))

        val booleanBody = """{"code":200,"data":false}"""
        val booleanResp = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(booleanBody.toResponseBody("application/json".toMediaType()))
            .build()
        assertEquals(booleanBody, booleanResp.reencryptOfficialResponseForSdk(sdkTs, fixedTs).body.string())
    }

    @Test fun `untrusted hosts and requests without SDK token are unchanged`() {
        val foreign = Request.Builder().url("https://foreign.example/login")
            .header("tokenparam", "1700000000,2.0.20").get().build()
        val unsigned = Request.Builder().url("https://api.example/").get().build()

        assertSame(foreign, foreign.withOfficialApiRequest(domains))
        assertSame(unsigned, unsigned.withOfficialApiRequest(domains))
    }

    @Test fun `domain server fetch swaps first two SDK mirrors to prefer Hong Kong before Singapore`() {
        val mirrors = listOf(
            "https://c01.mirror.example/newsvr-2025.txt",
            "https://c02.mirror.example/newsvr-2025.txt",
        )
        val firstReq = Request.Builder().url(mirrors[0]).get().build()
        val secondReq = Request.Builder().url(mirrors[1]).get().build()
        val unrelated = Request.Builder().url("https://c01.mirror.example/other.txt").get().build()

        assertEquals("c02.mirror.example", firstReq.withOfficialDomainServerOrder(mirrors).url.host)
        assertEquals("c01.mirror.example", secondReq.withOfficialDomainServerOrder(mirrors).url.host)
        assertSame(unrelated, unrelated.withOfficialDomainServerOrder(mirrors))
    }

    @Test fun `filterOfficialApiDomains removes excluded Line 5 while preserving other mirrors`() {
        val line5 = "www." + "cdn" + "utc.me"
        val filtered = filterOfficialApiDomains(listOf("api1.example", line5, "api2.example"))
        assertEquals(listOf("api1.example", "api2.example"), filtered)
        // If only Line 5 is present, never collapse the pool to empty.
        assertEquals(listOf(line5), filterOfficialApiDomains(listOf(line5)))
    }
}

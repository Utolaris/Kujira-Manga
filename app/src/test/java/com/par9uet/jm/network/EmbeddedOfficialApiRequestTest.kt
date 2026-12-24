package com.par9uet.jm.network

import io.github.jukomu.jmcomic.core.constant.JmConstants
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool
import okhttp3.FormBody
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EmbeddedOfficialApiRequestTest {
    @Test fun languageSelectionPreservesPerRequestSdkTokensAndLoginForm() {
        val domains = setOf("api.example")
        for (timestamp in listOf("1700000000", "1700000001")) {
            val token = JmCryptoTool.generateToken(timestamp, JmConstants.APP_TOKEN_SECRET, "")
            val request = Request.Builder().url("https://api.example/search")
                .header("token", token[0]).header("tokenparam", token[1]).build()
            val localized = request.withEmbeddedLang(domains, "CN")
            assertEquals("CN", localized.url.queryParameter("lang"))
            assertEquals(request.headers, localized.headers)
            val login = request.newBuilder().url("https://api.example/login")
                .post(FormBody.Builder().add("username", "test").build()).build()
            assertSame(login, login.withEmbeddedLang(domains, "CN"))
        }
    }
}

package com.par9uet.jm.retrofit

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.encryptOfficialResponse
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.retrofit.interceptor.BaseUrlInterceptor
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.retrofit.service.RemoteSettingService
import com.par9uet.jm.storage.ApiEndpointPreference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class RetrofitCookieIsolationTest {
    @Test
    fun publicRequestsIgnoreSetCookieAcrossPathsAndHosts() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val endpoint = object : ApiEndpointPreference {
                override val apiEndpoint = MutableStateFlow(server.url("/").toString())
            }
            val retrofit = createPublicRetrofit(
                baseUrlInterceptor = BaseUrlInterceptor(endpoint),
                toastManager = ToastManager(),
                dns = Dns.SYSTEM,
                userAgentProvider = DeviceWebViewUserAgent::currentOrChromeFallback,
            )
            val comics = retrofit.create(ComicService::class.java)
            val settings = retrofit.create(RemoteSettingService::class.java)
            for ((index, path) in listOf("/promote?lang=CN", "/setting", "/promote?lang=CN").withIndex()) {
                if (index == 2) endpoint.apiEndpoint.value = "http://127.0.0.1:${server.port}"
                val payload = if (path == "/setting") """{"img_host":"img.test"}""" else "[]"
                val encoded = encryptOfficialResponse(payload, PublicApiSignature.timestamp)
                server.enqueue(
                    MockResponse.Builder()
                        .body("""{"code":200,"data":"$encoded"}""")
                        .addHeader("Set-Cookie", "AVS=foreign; Path=/")
                        .build(),
                )
                if (path == "/setting") {
                    assertEquals("img.test", settings.getRemoteSetting().data?.img_host)
                } else {
                    assertEquals(0, comics.getHomeSwiperComicList("CN").data?.size)
                }
                val request = server.takeRequest()
                assertEquals(path, request.target)
                assertNull(request.headers["Cookie"])
                assertEquals("${PublicApiSignature.timestamp},2.1.14", request.headers["Tokenparam"])
                assertEquals(PublicApiSignature.token, request.headers["Token"])
                assertEquals("com.a7m3p9xv.t6qk2z8.app", request.headers["X-Requested-With"])
                assertEquals(DeviceWebViewUserAgent.currentOrChromeFallback(), request.headers["User-Agent"])
            }
        }
    }

    @Test fun baseUrlInterceptorFallsBackToNextCandidateOnServerError() {
        MockWebServer().use { primaryServer ->
            MockWebServer().use { backupServer ->
                primaryServer.start()
                backupServer.start()
                primaryServer.enqueue(MockResponse.Builder().code(500).body("boom").build())
                backupServer.enqueue(MockResponse.Builder().code(200).body("ok-from-backup").build())

                val primaryUrl = primaryServer.url("/").toString().removeSuffix("/")
                val backupUrl = backupServer.url("/").toString().removeSuffix("/")
                val pref = object : ApiEndpointPreference {
                    override val apiEndpoint = MutableStateFlow(primaryUrl)
                }
                val client = okhttp3.OkHttpClient.Builder()
                    .addInterceptor(BaseUrlInterceptor(pref, listOf(primaryUrl, backupUrl)))
                    .build()

                client.newCall(Request.Builder().url("http://example.invalid/promote?lang=CN").build())
                    .execute().use { response ->
                        assertEquals(200, response.code)
                        assertEquals("ok-from-backup", response.body.string())
                    }
                assertEquals(1, primaryServer.requestCount)
                assertEquals(1, backupServer.requestCount)
            }
        }
    }

    @Test fun baseUrlInterceptorDoesNotFallBackForUnlistedCustomEndpoint() {
        MockWebServer().use { customServer ->
            MockWebServer().use { otherServer ->
                customServer.start()
                otherServer.start()
                customServer.enqueue(MockResponse.Builder().code(503).body("unavailable").build())

                val customUrl = customServer.url("/").toString().removeSuffix("/")
                val otherUrl = otherServer.url("/").toString().removeSuffix("/")
                val pref = object : ApiEndpointPreference {
                    override val apiEndpoint = MutableStateFlow(customUrl)
                }
                val client = okhttp3.OkHttpClient.Builder()
                    .addInterceptor(BaseUrlInterceptor(pref, listOf(otherUrl)))
                    .build()

                client.newCall(Request.Builder().url("http://example.invalid/promote").build())
                    .execute().use { response ->
                        assertEquals(503, response.code)
                    }
                assertEquals(1, customServer.requestCount)
                assertEquals(0, otherServer.requestCount)
            }
        }
    }
}

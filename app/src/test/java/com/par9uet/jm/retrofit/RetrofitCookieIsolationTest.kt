package com.par9uet.jm.retrofit

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.encryptOfficialResponse
import com.par9uet.jm.network.FixedApiRoute
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.retrofit.service.RemoteSettingService
import com.par9uet.jm.storage.ApiEndpointPreference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.Before
import org.junit.After
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RetrofitCookieIsolationTest {
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun publicRequestsIgnoreSetCookieAcrossPathsAndHosts() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val endpoint = object : ApiEndpointPreference {
                override val apiEndpoint = MutableStateFlow(server.url("/").toString())
            }
            val retrofit = createPublicRetrofit(FixedApiRoute(endpoint).publicInterceptors, ToastManager(), Dns.SYSTEM)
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
                    assertEquals("img.test", settings.getRemoteSetting(3, "TW", 123).data?.img_host)
                } else {
                    assertEquals(0, comics.getHomeSwiperComicList("CN").data?.size)
                }
                val request = server.takeRequest()
                assertEquals(if (path == "/setting") "/setting?app_img_shunt=3&lang=TW&t=123" else path, request.target)
                assertNull(request.headers["Cookie"])
                assertNull(request.headers["Authorization"])
                assertNull(request.headers["X-Requested-With"])
                assertEquals(
                    com.par9uet.jm.network.DeviceWebViewUserAgent.currentOrChromeFallback(),
                    request.headers["User-Agent"],
                )
                assertEquals("${PublicApiSignature.timestamp},2.1.15", request.headers["Tokenparam"])
                assertEquals(PublicApiSignature.token, request.headers["Token"])
            }
        }
    }

    @Test fun onlyManualSelectionMovesPublicRequestsToAnotherServer() {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.start()
                second.start()
                val pref = object : ApiEndpointPreference {
                    override val apiEndpoint = MutableStateFlow(first.url("/").toString())
                }
                val retrofit = createPublicRetrofit(FixedApiRoute(pref).publicInterceptors, ToastManager(), Dns.SYSTEM)
                val request = Request.Builder().url("https://placeholder.com/promote?lang=CN").build()
                first.enqueue(MockResponse.Builder().code(502).build())
                first.enqueue(MockResponse.Builder().code(302).addHeader("Location", second.url("/")).build())
                second.enqueue(MockResponse.Builder().body("chosen").build())
                retrofit.callFactory().newCall(request).execute().use { assertEquals(302, it.code) }
                assertEquals(2, first.requestCount)
                assertEquals(0, second.requestCount)
                pref.apiEndpoint.value = second.url("/").toString()
                retrofit.callFactory().newCall(request).execute().use { assertEquals("chosen", it.body.string()) }
                assertEquals("/promote?lang=CN", second.takeRequest().target)
            }
        }
    }
}

package com.par9uet.jm.network

import com.par9uet.jm.storage.ApiEndpointPreference
import io.github.jukomu.jmcomic.api.enums.ForumMode
import io.github.jukomu.jmcomic.api.model.FavoriteQuery
import io.github.jukomu.jmcomic.api.model.ForumQuery
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import io.github.jukomu.jmcomic.core.config.JmConfiguration
import io.github.jukomu.jmcomic.core.net.OkHttpBuilder
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedApiRouteTest {
    @Test fun realSdkKeepsAllBusinessRequestsOnTheSelectedLineEvenAfterTimeouts() {
        val prefs = object : ApiEndpointPreference {
            override val apiEndpoint = MutableStateFlow("https://a.test")
        }
        val executor = EmbeddedTaskExecutor(Executors.newSingleThreadExecutor()) { }
        val config = JmConfiguration.Builder().executor(executor).apiDomains(listOf("sdk.test"))
            .retryTimes(0).closeTimeoutMs(100).build()
        val context = OkHttpBuilder.build(config)
        val seen = CopyOnWriteArrayList<String>()
        val http = context.client.newBuilder()
            .fixedApiRoute(FixedApiRoute(prefs))
            .addInterceptor(IdempotentReadRetryInterceptor(backoffScheduleMs = longArrayOf()))
            .addInterceptor { chain ->
                val request = chain.request()
                seen += "${request.method} ${request.url.host}${request.url.encodedPath}"
                throw SocketTimeoutException("offline test")
            }.build()
        val client = JmApiClient(config, http, context.cookieManager, context.domainManager)
        try {
            executor.submit {}.get(5, TimeUnit.SECONDS)
            assertTrue(seen.toString(), seen.isEmpty())
            seen.clear()
            fun checkCall(expected: String, call: () -> Unit) {
                runCatching(call)
                assertEquals(List(if (expected.startsWith("GET")) 2 else 1) { expected }, seen.toList())
                seen.clear()
            }
            checkCall("GET a.test/album") { client.getAlbum("12") }
            checkCall("GET a.test/forum") { client.getComments(ForumQuery.album("12").mode(ForumMode.ALL).page(1).build()) }
            checkCall("GET a.test/favorite") { client.getFavorites(FavoriteQuery.Builder().folderId(0).page(1).build()) }
            checkCall("POST a.test/favorite") { client.toggleAlbumFavorite("12", "0") }
            checkCall("POST a.test/comment") { client.postComment("12", "test") }
            checkCall("POST a.test/login") { client.login("test", "test") }
            prefs.apiEndpoint.value = "https://b.test"
            checkCall("GET b.test/watch_list") { client.getWatchHistory(1) }
        } finally {
            client.close()
            executor.shutdownNow()
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test fun chapterRequestUsesSelectedLineAndDeviceHeaders() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val prefs = object : ApiEndpointPreference {
                override val apiEndpoint = MutableStateFlow("https://unselected.invalid")
            }
            val http = OkHttpClient.Builder()
                .fixedApiRoute(FixedApiRoute(prefs))
                .addInterceptor { chain ->
                    val incoming = chain.request()
                    val trusted = setOf(incoming.url.host)
                    val request = incoming
                        .withEmbeddedLang(trusted, "CN")
                    chain.proceed(request)
                }.build()
            prefs.apiEndpoint.value = server.url("/").toString()
            server.enqueue(MockResponse.Builder().body("""{"code":200,"data":"unused"}""").build())
            try {
                val request = Request.Builder().url("https://jm-placeholder.domain.com/comic_read?id=42").get().build()
                http.newCall(request).execute().use { response ->
                    assertEquals(200, response.code)
                }
                val recorded = server.takeRequest()
                assertEquals("/comic_read?id=42&lang=CN", recorded.target)
                assertEquals(DeviceWebViewUserAgent.currentOrChromeFallback(), recorded.headers["User-Agent"])
                assertEquals(null, recorded.headers["X-Requested-With"])
                assertEquals(1, server.requestCount)
            } finally {
                http.dispatcher.executorService.shutdownNow()
                http.connectionPool.evictAll()
            }
        }
    }}

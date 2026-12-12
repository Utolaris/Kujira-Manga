package com.par9uet.jm.data.comic

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.encryptOfficialResponse
import com.par9uet.jm.retrofit.createPublicRetrofit
import com.par9uet.jm.retrofit.interceptor.BaseUrlInterceptor
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.storage.ApiEndpointPreference
import com.par9uet.jm.storage.ContentLanguagePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.Dns

class NetworkHomeLanguageTest {
    @Test
    fun promoteSendsCurrentLanguageOnEveryRequest() = runTest {
        MockWebServer().use { server ->
            server.start()
            val preferences = object : ContentLanguagePreferences {
                override val appLanguage = MutableStateFlow("CN")
            }
            val endpoint = object : ApiEndpointPreference {
                override val apiEndpoint = MutableStateFlow(server.url("/").toString())
            }
            val service = createPublicRetrofit(BaseUrlInterceptor(endpoint), ToastManager(), Dns.SYSTEM)
                .create(ComicService::class.java)
            val source = RetrofitNetworkHomeDataSource(service, preferences)
            val encoded = encryptOfficialResponse("[]", PublicApiSignature.timestamp)
                .chunked(12).joinToString("\\n")
            for (language in listOf("CN", "TW", "CN")) {
                preferences.appLanguage.value = language
                server.enqueue(MockResponse.Builder().body("""{"code":200,"data":"$encoded"}""").build())
                assertTrue(source.getHomePage() is NetWorkResult.Success)
                assertEquals("/promote?lang=$language", server.takeRequest().target)
            }
        }
    }
}

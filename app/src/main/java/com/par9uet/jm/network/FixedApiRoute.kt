package com.par9uet.jm.network

import com.par9uet.jm.storage.ApiEndpointPreference
import io.github.jukomu.jmcomic.core.constant.JmConstants
import io.github.jukomu.jmcomic.core.net.interceptor.RetryAndDomainRedirectInterceptor
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

private val PLACEHOLDERS = setOf(JmConstants.PLACEHOLDER_HOST, "placeholder.com")

/** Read the saved line once per call, before retries. Only business placeholders may enter. */
internal class FixedApiRoute(private val preference: ApiEndpointPreference) : Interceptor {
    val endpoint get() = preference.apiEndpoint.value.toHttpUrl()

    val publicInterceptors: List<Interceptor> get() = listOf(this, IdempotentReadRetryInterceptor())

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val target = endpoint
        // SDK 2.x may already address the selected endpoint directly (loginHost / used domain).
        // Only that endpoint and placeholders may enter; domain discovery/probes are still blocked.
        if (!request.url.isHttps || (request.url.host !in PLACEHOLDERS && request.url.host != target.host)) {
            throw IOException("已固定 API 线路，跳过 SDK 域名发现与探测")
        }
        // Only Retrofit owns /setting. SDK initialization otherwise fetches it again without a shunt.
        if (request.url.host == JmConstants.PLACEHOLDER_HOST && request.url.encodedPath == "/setting") {
            throw SdkSettingsSkipped()
        }
        val url = request.url.newBuilder()
            .scheme(target.scheme).host(target.host).port(target.port).build()
        // The session interceptor alone may attach credentials after HTTPS host validation.
        val routed = request.newBuilder().url(url)
            .removeHeader("Host")
            .removeHeader("Cookie")
            .removeHeader("Authorization")
            .removeHeader("X-Requested-With")
            // 官方 app 运行在 Capacitor WebView 里，UA 是设备真实 WebView UA；SDK 默认的
            // Android 9 / Chrome 91 指纹只会在本拦截器之后被覆盖，所以这里统一写回设备 UA。
            .header("User-Agent", DeviceWebViewUserAgent.currentOrChromeFallback())
            .build()
        return chain.proceed(routed)
    }
}

internal class SdkSettingsSkipped : IOException("图源配置由应用统一管理")

/** Replace the SDK's host chooser, keeping its cookie jar and timeouts while unifying UA. */
internal fun OkHttpClient.Builder.fixedApiRoute(route: FixedApiRoute): OkHttpClient.Builder = apply {
    interceptors().removeAll { it is RetryAndDomainRedirectInterceptor }
    followRedirects(false)
    retryOnConnectionFailure(false)
    addInterceptor(route)
}

package com.par9uet.jm.network

import io.github.jukomu.jmcomic.core.net.model.JmApiResponse
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import io.github.jukomu.jmcomic.core.constant.JmConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request

/** SDK 未封装 blogs/blog，复用其签名、固定线路、DoH 和活动会话，不另建 HTTP 客户端。 */
class EmbeddedDinnerApi(private val clientProvider: () -> JmApiClient) {
    suspend fun get(path: String, parameters: Map<String, String>): String = withContext(Dispatchers.IO) {
        require(path == "blogs" || path == "blog")
        val client = clientProvider()
        // 与 SDK 内置 GET 相同，域名拦截器负责把占位 host 换成所选 API 域名。
        val url = HttpUrl.Builder().scheme("https").host(JmConstants.PLACEHOLDER_HOST).addPathSegment(path).apply {
            parameters.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val timestamp = (System.currentTimeMillis() / 1000).toString()
        val request = Request.Builder().url(url)
            .signOfficialApi(timestamp)
            .build()
        val api = JmApiResponse(client.executeRequest(request), timestamp)
        if (!api.isSuccess) api.requireSuccess()
        // 官方 HttpUtil 依次尝试主盐、备用盐；SDK 的 decodedData 只认主盐。
        decryptOfficialJson(api.encodedData, timestamp) ?: api.decodedData
    }
}

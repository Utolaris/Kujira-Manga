package com.par9uet.jm.retrofit.interceptor

import com.par9uet.jm.core.network.OfficialApiSignature
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

class TokenInterceptor(
    private val userAgentProvider: () -> String = { "" },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest: Request = chain.request()
        val userAgent = userAgentProvider()
        val newRequest = originalRequest.newBuilder()
            .header("Tokenparam", PublicApiSignature.tokenParam)
            .header("Token", PublicApiSignature.token)
            .header(OfficialApiSignature.HEADER_X_REQUESTED_WITH, OfficialApiSignature.REQUESTED_WITH)
            .apply { if (userAgent.isNotBlank()) header("User-Agent", userAgent) }
            .build()
        return chain.proceed(newRequest)
    }
}

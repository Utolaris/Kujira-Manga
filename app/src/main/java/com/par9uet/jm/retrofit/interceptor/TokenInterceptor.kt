package com.par9uet.jm.retrofit.interceptor

import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

class TokenInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest: Request = chain.request()
        val newRequest = originalRequest.newBuilder()
            .header("Tokenparam", PublicApiSignature.tokenParam)
            .header("Token", PublicApiSignature.token)
            .build()
        return chain.proceed(newRequest)
    }
}

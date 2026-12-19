package com.par9uet.jm.retrofit

import com.par9uet.jm.network.apiTraffic
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.network.applyAppHttpDefaults
import com.par9uet.jm.network.applyHttpLogging
import com.par9uet.jm.retrofit.converter.ResponseConverterFactory
import com.par9uet.jm.retrofit.interceptor.BaseUrlInterceptor
import com.par9uet.jm.retrofit.interceptor.ToastInterceptor
import com.par9uet.jm.retrofit.interceptor.TokenInterceptor
import java.util.concurrent.TimeUnit
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import retrofit2.Retrofit

/** Both public endpoints are GET requests returning encrypted ResponseWrapper payloads. */
internal fun createPublicRetrofit(
    baseUrlInterceptor: BaseUrlInterceptor,
    toastManager: ToastManager,
    dns: Dns,
    connectionPool: ConnectionPool = ConnectionPool(5, 60, TimeUnit.SECONDS),
    httpCache: Cache? = null,
): Retrofit {
    val client = OkHttpClient.Builder()
        .applyAppHttpDefaults(
            dns = dns,
            connectionPool = connectionPool,
            cache = httpCache,
            connectSeconds = 8,
            readSeconds = 12,
            writeSeconds = 12,
            callSeconds = 25,
        )
        .addInterceptor(ToastInterceptor(toastManager))
        .addInterceptor(baseUrlInterceptor)
        .retryOnConnectionFailure(false)
        .addInterceptor(apiTraffic)
        .addInterceptor(TokenInterceptor())
        .applyHttpLogging()
        .cookieJar(CookieJar.NO_COOKIES)
        .build()
    return Retrofit.Builder()
        .baseUrl("https://placeholder.com/") // Replaced by BaseUrlInterceptor on every attempt.
        .client(client)
        .addConverterFactory(ResponseConverterFactory(toastManager))
        .build()
}

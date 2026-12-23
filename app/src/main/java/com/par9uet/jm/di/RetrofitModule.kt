package com.par9uet.jm.di

import com.par9uet.jm.data.models.AVAILABLE_APIS
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.retrofit.createPublicRetrofit
import com.par9uet.jm.retrofit.interceptor.BaseUrlInterceptor
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.retrofit.service.RemoteSettingService
import org.koin.dsl.module
import retrofit2.Retrofit

val retrofitModule = module {
    single { BaseUrlInterceptor(get(), AVAILABLE_APIS) }
    single {
        createPublicRetrofit(
            baseUrlInterceptor = get(),
            toastManager = get(),
            dns = get<DohManager>(),
            connectionPool = get(),
            httpCache = get(),
            userAgentProvider = DeviceWebViewUserAgent::currentOrChromeFallback,
        )
    }
    single { get<Retrofit>().create(ComicService::class.java) }
    single { get<Retrofit>().create(RemoteSettingService::class.java) }
}

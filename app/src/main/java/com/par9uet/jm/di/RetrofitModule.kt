package com.par9uet.jm.di

import com.par9uet.jm.network.DohManager
import com.par9uet.jm.retrofit.createPublicRetrofit
import com.par9uet.jm.network.FixedApiRoute
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.retrofit.service.RemoteSettingService
import org.koin.dsl.module
import retrofit2.Retrofit

val retrofitModule = module {
    single { FixedApiRoute(get()) }
    single {
        createPublicRetrofit(
            route = get<FixedApiRoute>().publicInterceptors,
            toastManager = get(),
            dns = get<DohManager>(),
            connectionPool = get(),
            httpCache = get(),
        )
    }
    single { get<Retrofit>().create(ComicService::class.java) }
    single { get<Retrofit>().create(RemoteSettingService::class.java) }
}

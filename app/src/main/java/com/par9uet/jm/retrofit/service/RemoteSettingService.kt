package com.par9uet.jm.retrofit.service

import com.par9uet.jm.retrofit.model.RemoteSettingResponse
import com.par9uet.jm.core.network.ResponseWrapper
import retrofit2.http.GET
import retrofit2.http.Query

interface RemoteSettingService {
    @GET("setting")
    suspend fun getRemoteSetting(
        @Query("app_img_shunt") sourceId: Int,
        @Query("lang") language: String,
        @Query("t") timestamp: Long,
    ): ResponseWrapper<RemoteSettingResponse>
}

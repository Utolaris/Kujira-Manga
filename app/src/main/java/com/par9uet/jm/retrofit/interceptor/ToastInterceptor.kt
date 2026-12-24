package com.par9uet.jm.retrofit.interceptor

import com.par9uet.jm.core.ToastManager
import okhttp3.Interceptor
import okhttp3.Response

class ToastInterceptor(
    private val toastManager: ToastManager
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())

        if (!response.isSuccessful) {
            val message = when (response.code) {
                421, 502, 504 -> "当前 API 线路不可用，可在设置中切换线路"
                else -> "网络错误: " + response.code
            }
            toastManager.showAsync(message)
        }
        return response
    }
}

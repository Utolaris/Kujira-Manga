package com.par9uet.jm.startup

import android.content.Context
import com.par9uet.jm.core.AppHaptics
import com.par9uet.jm.image.FixedImageSource
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.network.NetworkConnectivityWatcher
import com.par9uet.jm.network.installTrafficCooldowns
import okhttp3.ConnectionPool

/** 进程入口先恢复队列冷却，再允许 WorkManager 构造任务。 */
internal class ProcessStartup(
    private val pool: Lazy<ConnectionPool>,
    private val doh: Lazy<DohManager>,
    private val images: Lazy<FixedImageSource>,
) {
    companion object {
        fun prepare(context: Context) {
            AppHaptics.install(context)
            installTrafficCooldowns(context)
            // WebSettings.getDefaultUserAgent() 会初始化 WebView，必须在主线程跑一次；
            // 之后请求层只读缓存，统一发送设备真实 WebView UA（对齐 Capacitor 官方客户端）。
            DeviceWebViewUserAgent.warmUp(context)
        }
    }

    fun start(context: Context) {
        // 在同一次切网防抖后清理连接、刷新 DNS 并重置图源延迟记录。
        runCatching {
            val connections = pool.value
            val resolver = doh.value
            val hosts = images.value
            NetworkConnectivityWatcher.install(context, connections) {
                resolver.onNetworkChanged()
                hosts.onNetworkChanged()
            }
        }
    }
}

package com.par9uet.jm.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import com.par9uet.jm.utils.log
import okhttp3.ConnectionPool

/**
 * 切网防抖连接池清理器：Wi-Fi / 蜂窝切换时，旧的 Keep-Alive / HTTP/2 长连接容易成为半死连接
 * 并卡满读超时。忽略冷启动首次可用回调，仅在实际切换网络后防抖 500ms 调用 `evictAll()`。
 * 设计参考 Hyper-PiliPlus `lib/http/init.dart` 的 `_watchConnectivity`。
 */
internal class ConnectionPoolEvictionDebouncer(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val schedule: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val onEvict: () -> Unit,
) {
    private var lastNetworkKey: String? = null
    private var cancelPending: (() -> Unit)? = null

    @Synchronized
    fun onNetworkAvailable(networkKey: String) {
        val previous = lastNetworkKey
        lastNetworkKey = networkKey
        // 首次启动收到默认网络不触发清理，避免驱逐刚建立的冷启动连接。
        if (previous == null || previous == networkKey) return
        scheduleEviction()
    }

    @Synchronized
    fun onNetworkLost(networkKey: String) {
        if (lastNetworkKey == networkKey) {
            lastNetworkKey = LOST_SENTINEL
        }
    }

    private fun scheduleEviction() {
        cancelPending?.invoke()
        cancelPending = schedule(debounceMs) {
            synchronized(this) { cancelPending = null }
            onEvict()
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 500L
        private const val LOST_SENTINEL = "__lost__"
    }
}

object NetworkConnectivityWatcher {
    @Volatile
    private var installed = false

    fun install(
        context: Context,
        connectionPool: ConnectionPool,
        onNetworkChanged: () -> Unit = {},
    ) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val connectivityManager = context.applicationContext
                .getSystemService(ConnectivityManager::class.java) ?: return
            val handler = Handler(Looper.getMainLooper())
            val debouncer = ConnectionPoolEvictionDebouncer(
                schedule = { delayMs, action ->
                    val runnable = Runnable { action() }
                    handler.postDelayed(runnable, delayMs)
                    val cancel: () -> Unit = { handler.removeCallbacks(runnable) }
                    cancel
                },
                onEvict = {
                    runCatching {
                        connectionPool.evictAll()
                        onNetworkChanged()
                        log("Network", "检测到网络切换，已清理共享 OkHttp 空闲连接池与 DoH 缓存/连接池")
                    }
                },
            )
            runCatching {
                connectivityManager.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            debouncer.onNetworkAvailable(network.toString())
                        }

                        override fun onLost(network: Network) {
                            debouncer.onNetworkLost(network.toString())
                        }
                    },
                )
                installed = true
            }
        }
    }
}

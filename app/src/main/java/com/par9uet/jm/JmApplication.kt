package com.par9uet.jm

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.ImageDecoderDecoder
import com.par9uet.jm.di.appModule
import com.par9uet.jm.di.cacheModule
import com.par9uet.jm.di.coilModule
import com.par9uet.jm.di.comicModule
import com.par9uet.jm.di.databaseModule
import com.par9uet.jm.di.favoriteModule
import com.par9uet.jm.di.retrofitModule
import com.par9uet.jm.di.userModule
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.core.AppHaptics
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin

private val moduleList = listOf(
    appModule,
    coilModule,
    comicModule,
    retrofitModule,
    userModule,
    com.par9uet.jm.di.dinnerModule,
    com.par9uet.jm.di.notificationModule,
    databaseModule,
    favoriteModule,
    cacheModule,
)

class JmApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppHaptics.install(this)
        com.par9uet.jm.network.installTrafficCooldowns(this)

        startKoin {
            androidContext(this@JmApplication)
            workManagerFactory()
            modules(moduleList)
        }

        // 切网防抖统一清理空闲连接池、DoH 缓存/连接池并刷新 CDN 健康探针，避免多次驱逐刚建好的新连接。
        runCatching {
            val koin = org.koin.core.context.GlobalContext.get()
            val pool = koin.get<okhttp3.ConnectionPool>()
            val dohManager = koin.get<com.par9uet.jm.network.DohManager>()
            val imageHostHealthManager = koin.get<com.par9uet.jm.image.JmImageHostHealthManager>()
            com.par9uet.jm.network.NetworkConnectivityWatcher.install(this, pool) {
                dohManager.onNetworkChanged()
                imageHostHealthManager.onNetworkChanged()
            }
        }

        // WebSettings.getDefaultUserAgent() 会初始化 WebView，必须在主线程跑一次；
        // 之后请求层只读缓存，把 SDK 硬编码的 Android 9 / Chrome 91 UA 换成设备真实的 WebView UA。
        DeviceWebViewUserAgent.warmUp(this)
    }

    /**
     * 默认全局 ImageLoader 只服务阅读器加载动画等零散请求（首个使用者才触发创建）。
     * 封面管线走 CoverImageLoaderHolder 的独立实例（自建缓存上限与 OkHttp 连接池），
     * 不经过这里，两者互不影响。
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(ImageDecoderDecoder.Factory()) }
        .build()
}

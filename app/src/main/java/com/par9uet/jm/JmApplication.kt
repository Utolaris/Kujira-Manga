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
import com.par9uet.jm.startup.ProcessStartup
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
        ProcessStartup.prepare(this)
        val application = startKoin {
            androidContext(this@JmApplication)
            workManagerFactory()
            modules(moduleList)
        }
        application.koin.get<ProcessStartup>().start(this)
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

package com.par9uet.jm.di

import com.par9uet.jm.data.comic.ComicEmbeddedDataSource
import com.par9uet.jm.data.comic.EmbeddedComicDataSource
import com.par9uet.jm.data.comic.NetworkHomeDataSource
import com.par9uet.jm.data.comic.RetrofitNetworkHomeDataSource
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.network.AuthenticatedEmbeddedClient
import com.par9uet.jm.network.AuthenticatedRequestGate
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.network.EmbeddedRequestLanguageProvider
import com.par9uet.jm.network.EmbeddedUserAgentProvider
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.repository.impl.ComicRepositoryImpl
import com.par9uet.jm.network.EmbeddedClientManager
import com.par9uet.jm.reader.coordinator.ReaderImagePipeline
import com.par9uet.jm.reader.ReaderPagePipeline
import com.par9uet.jm.session.AuthenticatedSessionGate
import com.par9uet.jm.ui.viewModel.ComicDetailViewModel
import com.par9uet.jm.ui.viewModel.ComicReadViewModel
import com.par9uet.jm.ui.viewModel.ExtractCodeViewModel
import com.par9uet.jm.ui.viewModel.HomeViewModel
import com.par9uet.jm.ui.viewModel.SearchViewModel
import com.par9uet.jm.ui.viewModel.WeekViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val comicModule = module {
    // 设备真实 WebView UA 的来源；由 JmApplication.onCreate 在主线程预热一次。
    // 用 lambda 绑定而不是注入 Context —— 保持 Koin 图不依赖 androidContext。
    single<EmbeddedUserAgentProvider> { EmbeddedUserAgentProvider { DeviceWebViewUserAgent.current() } }
    // 服务端内容语言。同样用 lambda 绑定：拦截器在请求线程调用，只读 StateFlow 当前值。
    single<EmbeddedRequestLanguageProvider> {
        EmbeddedRequestLanguageProvider { get<LocalSettingManager>().appLanguage.value }
    }
    single {
        EmbeddedClientManager(
            get(),
            get(),
            get(),
            com.par9uet.jm.network.createSharedCookielessDohClient(get<DohManager>(), get(), get()),
            get(),
        )
    }
    // The network client only knows the ordering port; the session gate (which funnels
    // requests through UserManager's executor during restoration) is bound here so the
    // orchestration ownership stays in the session layer.
    single {
        val gate = AuthenticatedSessionGate(get())
        AuthenticatedEmbeddedClient(
            get(),
            object : AuthenticatedRequestGate {
                override suspend fun <T> run(block: suspend () -> T): T = gate.run(block)
            },
        )
    }
    single { RetrofitNetworkHomeDataSource(get(), get()) } bind NetworkHomeDataSource::class
    single {
        EmbeddedComicDataSource(get(), get(), get(), get())
    } bind ComicEmbeddedDataSource::class
    single {
        val manager = get<EmbeddedClientManager>()
        ComicRepositoryImpl(get(), get(), manager::readScope, manager::chapterScope)
    } bind ComicRepository::class
    single<com.par9uet.jm.reader.atom.LocalChapterFiles> { com.par9uet.jm.reader.atom.DeviceLocalChapterFiles(get()) }
    single { com.par9uet.jm.reader.molecule.LoadLocalChapter(get(), get()) }
    single {
        // ReaderPreferences 也是 LocalSettingManager 的别名，这里取同一实例的预算流：
        // 调低额度时阅读磁盘缓存要当场按新份额回收，而不是等下一次写入。
        val settings = get<LocalSettingManager>()
        ReaderImagePipeline(
            get(),
            get(),
            get(),
            get(),
            get(),
            cacheBudgetMb = settings.cacheBudgetMb,
            downloadExemptFromCacheLimit = settings.downloadExemptFromCacheLimit,
        )
    } bind ReaderPagePipeline::class

    viewModel { HomeViewModel(get(), get(), get(), get(), get(), get(), get()) }
    viewModel { SearchViewModel(get(), get(), get(), get(), get(), get()) }
    viewModel { WeekViewModel(get(), get()) }
    viewModel {
        ComicDetailViewModel(
            get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(),
            loadFavoriteFolderChoices = get(),
            moveFavorites = get(),
            consumeFavoriteFolderHint = get<LocalSettingManager>()::consumeFavoriteFolderHint,
        )
    }
    viewModel {
        ComicReadViewModel(
            get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(),
            loadFavoriteFolderChoices = get(),
            moveFavorites = get(),
        )
    }
    viewModel { ExtractCodeViewModel(get(), get()) }
}

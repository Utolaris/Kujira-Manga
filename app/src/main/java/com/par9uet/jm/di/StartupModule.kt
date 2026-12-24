package com.par9uet.jm.di

import com.par9uet.jm.core.concurrent.BackgroundWork
import com.par9uet.jm.favorites.sync.FavoriteSyncRequester
import com.par9uet.jm.network.RemoteConfigManager
import com.par9uet.jm.notification.NotificationUnreadCoordinator
import com.par9uet.jm.startup.PostStartupCoordinator
import com.par9uet.jm.startup.ProcessStartup
import com.par9uet.jm.startup.StartupCacheCleanup
import com.par9uet.jm.storage.HistorySearchManager
import com.par9uet.jm.storage.LocalBrowseHistoryManager
import com.par9uet.jm.storage.ReadHistoryManager
import com.par9uet.jm.update.AutoUpdateChecker
import com.par9uet.jm.utils.ensureAppNotificationChannels
import org.koin.dsl.module

/** Only bind work here. Opening the database, reading settings and creating HTTP clients wait for their phase. */
internal val startupModule = module {
    single { ProcessStartup(lazy { get() }, lazy { get() }, lazy { get() }) }
    single {
        PostStartupCoordinator(
            scope = get(),
            workContext = get<BackgroundWork>().context,
            foregroundWork = get(),
            doh = lazy { get() },
            settings = lazy { get() },
            user = lazy { get() },
            mode = lazy { get() },
            toastManager = get(),
            refreshConfig = { get<RemoteConfigManager>().refresh() },
            loadSearchHistory = { get<HistorySearchManager>().load() },
            loadReadHistory = { get<ReadHistoryManager>().load() },
            loadLocalHistory = { get<LocalBrowseHistoryManager>().load() },
            installChannels = { ensureAppNotificationChannels(get()) },
            home = get(),
            awaitFavorites = { get<FavoriteSyncRequester>().awaitIdle() },
            checkUpdates = { get<AutoUpdateChecker>().checkOnce() },
            checkCache = { get<StartupCacheCleanup>().checkOnce() },
            checkUnread = { get<NotificationUnreadCoordinator>().checkOnce() },
        )
    }
}

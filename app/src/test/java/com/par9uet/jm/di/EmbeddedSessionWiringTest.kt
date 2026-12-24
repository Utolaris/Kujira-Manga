package com.par9uet.jm.di

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.data.comic.ComicEmbeddedDataSource
import com.par9uet.jm.retrofit.service.ComicService
import com.par9uet.jm.retrofit.service.RemoteSettingService
import com.par9uet.jm.storage.ApiEndpointPreference
import com.par9uet.jm.network.AuthenticatedEmbeddedClient
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.session.UserRepository
import com.par9uet.jm.session.UserContentRepository
import com.par9uet.jm.storage.CookieStorage
import com.par9uet.jm.storage.DohPreferences
import com.par9uet.jm.storage.DohPreferencesEditor
import com.par9uet.jm.storage.DohSettingsState
import com.par9uet.jm.storage.UserStorage
import com.par9uet.jm.core.model.User
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * Resolves the embedded-API session chain the same way production wires it. A missing Koin
 * definition here used to crash the app at startup (AuthenticatedEmbeddedClient disappeared
 * from the graph while its consumers kept resolving), which no screen-level test catches.
 */
class EmbeddedSessionWiringTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `embedded client, user repository and embedded data source all resolve`() {
        val app = koinApplication {
            modules(
                userModule,
                comicModule,
                retrofitModule,
                module {
                    single<CookieStorage> { InMemoryCookieStorage() }
                    single<UserStorage> { InMemoryUserStorage() }
                    single { com.par9uet.jm.session.SessionReadinessHolder() }
                    single { DohManager(NoOpDohPreferences(), NoOpDohPreferencesEditor()) }
                    single { okhttp3.ConnectionPool() }
                    single { okhttp3.Cache(temporaryFolder.newFolder("http-cache"), 1024L * 1024L) }
                    single<com.par9uet.jm.network.EmbeddedRequestLanguageProvider> {
                        com.par9uet.jm.network.EmbeddedRequestLanguageProvider { "CN" }
                    }
                    single<com.par9uet.jm.storage.ContentLanguagePreferences> {
                        object : com.par9uet.jm.storage.ContentLanguagePreferences {
                            override val appLanguage = MutableStateFlow("CN")
                        }
                    }
                    single { ToastManager() }
                    single<ApiEndpointPreference> {
                        object : ApiEndpointPreference {
                            override val apiEndpoint = MutableStateFlow("https://api.test")
                        }
                    }
                },
            )
        }
        val koin = app.koin
        try {
            assertNotNull(koin.get<AuthenticatedEmbeddedClient>())
            assertSame(koin.get<UserRepository>(), koin.get<UserContentRepository>())
            assertNotNull(koin.get<ComicEmbeddedDataSource>())
            assertNotNull(koin.get<ComicRepository>())
            assertNotNull(koin.get<ComicService>())
            assertNotNull(koin.get<RemoteSettingService>())
        } finally {
            app.close()
        }
    }

    private class InMemoryCookieStorage : CookieStorage {
        override val state = MutableStateFlow<List<okhttp3.Cookie>?>(null)
        private var cookies: List<okhttp3.Cookie> = emptyList()
        override fun set(cookieStore: List<okhttp3.Cookie>): Boolean {
            cookies = cookieStore
            return true
        }
        override fun get(): List<okhttp3.Cookie> = cookies
        override fun remove() { cookies = emptyList() }
    }

    private class InMemoryUserStorage : UserStorage {
        private var stored: User = User.create()
        override fun get(): User = stored
        override fun set(user: User) { stored = user }
        override fun remove() { stored = User.create() }
    }

    private class NoOpDohPreferences : DohPreferences {
        override val doh = MutableStateFlow(DohSettingsState(enabled = false))
    }

    private class NoOpDohPreferencesEditor : DohPreferencesEditor {
        override fun persistEnabled(enabled: Boolean) = true
        override fun persistAutoStart(enabled: Boolean) = true
        override fun persistAutoSelectFastest(enabled: Boolean) = true
        override fun persistServer(serverId: String) = true
        override fun persistCustomServer(name: String, url: String) = true
        override fun persistUseDeviceCertificates(enabled: Boolean) = true
        override fun persistPreferIpv6(enabled: Boolean) = true
    }
}

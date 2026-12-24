package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.data.models.APP_LANGUAGE_TRADITIONAL
import com.par9uet.jm.data.models.LocalSetting
import com.par9uet.jm.favorites.model.FavoriteSyncUiState
import com.par9uet.jm.favorites.sync.FavoriteSyncRequestKind
import com.par9uet.jm.favorites.sync.FavoriteSyncRequester
import com.par9uet.jm.storage.LocalSettingLoadResult
import com.par9uet.jm.storage.LocalSettingPersistence
import com.par9uet.jm.storage.StorageWriteResult
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.session.LocalModeTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val scheduler = TestCoroutineScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }
    private fun subscribedValue(vm: SettingsViewModel): SettingsUiState {
        val collected = java.util.concurrent.atomic.AtomicReference<SettingsUiState?>()
        val scope = kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(scheduler))
        val job = scope.launch { vm.uiState.collect { collected.set(it) } }
        scheduler.runCurrent()
        job.cancel()
        return requireNotNull(collected.get()) { "SettingsViewModel.uiState did not emit" }
    }

    private class InMemoryPersistence : LocalSettingPersistence {
        var stored: LocalSetting? = null
        var writable = true
        var persistCalls = 0
        override fun load() = stored?.let { LocalSettingLoadResult.Success(it) }
            ?: LocalSettingLoadResult.Missing
        override fun persist(localSetting: LocalSetting): StorageWriteResult {
            persistCalls++
            if (!writable) return StorageWriteResult.TemporaryUnavailable
            stored = localSetting
            return StorageWriteResult.Success
        }
    }

    private class FakeLocalModeSettings : LocalModeSettings {
        override val isLocalMode = MutableStateFlow(false)
        override val transition = MutableStateFlow<LocalModeTransition>(LocalModeTransition.Idle)
        override val isTransitioning = MutableStateFlow(false)

        override fun enter() = Unit

        override fun requestExit() = true
    }

    private class FakeSyncRequester : FavoriteSyncRequester {
        val requests = mutableListOf<FavoriteSyncRequestKind>()
        private val _state = MutableStateFlow(FavoriteSyncUiState())
        override val state: StateFlow<FavoriteSyncUiState> = _state.asStateFlow()
        override fun request(kind: FavoriteSyncRequestKind, folderId: Int) {
            requests += kind
        }

        override suspend fun initializeForLogin() = Unit
    }

    private fun buildViewModel(): Pair<SettingsViewModel, InMemoryPersistence> {
        val persistence = InMemoryPersistence()
        val manager = LocalSettingManager(persistence, RecordingLauncherApplier())

        // All contract params are backed by the same real manager instance, mirroring DI.
        val vm = SettingsViewModel(
            readerPreferences = manager,
            cacheNotificationPreferences = manager,
            appearancePreferences = manager,
            securityPreferences = manager,
            dohPreferences = manager,
            apiEndpointPreference = manager,
            contentLanguagePreferences = manager,
            miscSettings = manager,
            localSettingManager = manager,
            favoriteSyncRequester = FakeSyncRequester(),
            favoriteForceAlign = com.par9uet.jm.core.model.FavoriteForceAlign { },
            localModeSettings = FakeLocalModeSettings(),
            toastManager = com.par9uet.jm.core.ToastManager(),
        )
        return vm to persistence
    }

    @Test
    fun `template editing normalizes tags and only confirms durable changes`() {
        val (vm, persistence) = buildViewModel()
        val tags = vm.addTemplateTag(listOf("Cat"), " cat ")
        assertEquals(listOf("Cat"), tags)
        assertEquals(false, vm.saveBlockedTagTemplate(null, "", listOf(" ")))
        assertEquals(0, persistence.persistCalls)
        assertEquals(true, vm.saveBlockedTagTemplate(null, " ", tags))
        assertEquals("排除模板 1", vm.blockedTagTemplates.value.single().name)
        persistence.writable = false
        assertEquals(false, vm.saveBlockedTagTemplate(0, "new", listOf("dog")))
        assertEquals(false, vm.removeBlockedTagTemplate(0))
        assertEquals(tags, vm.blockedTagTemplates.value.single().tagList)
    }

    @Test
    fun `uiState composes from narrow preferences`() {
        val (vm, _) = buildViewModel()
        scheduler.runCurrent()

        val state = subscribedValue(vm)
        assertEquals("auto", state.theme)
        assertEquals(3, state.prefetchCount)
        // 默认简体 CN，对应官方 lang 参数；请求层据此给 GET 补 lang。
        assertEquals(com.par9uet.jm.data.models.APP_LANGUAGE_SIMPLIFIED, state.appLanguage)
    }

    @Test
    fun `selectAppLanguage publishes traditional through settings ui state`() {
        val (vm, _) = buildViewModel()

        vm.selectAppLanguage(APP_LANGUAGE_TRADITIONAL)
        scheduler.runCurrent()

        assertEquals(APP_LANGUAGE_TRADITIONAL, subscribedValue(vm).appLanguage)
    }

    @Test
    fun `catalog validation rejects unknown api`() {
        val (vm, _) = buildViewModel()
        try {
            vm.selectApi("https://unknown.example")
            throw AssertionError("expected require to fail")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `selectTheme validates catalog and applies`() {
        val (vm, _) = buildViewModel()

        vm.selectTheme("dark")
        scheduler.runCurrent()

        assertEquals("dark", subscribedValue(vm).theme)
        try {
            vm.selectTheme("solarized")
            throw AssertionError("expected require to fail")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `grid columns apply atomically through one intent`() {
        val (vm, persistence) = buildViewModel()

        vm.applyGridColumns(2, 3, 4, 5, 6)

        scheduler.runCurrent()
        val state = subscribedValue(vm)
        assertEquals(2, state.gridColumns.home)
        assertEquals(3, state.gridColumns.collect)
        assertEquals(4, state.gridColumns.download)
        assertEquals(5, state.gridColumns.history)
        assertEquals(6, state.gridColumns.search)
        assertEquals(1, persistence.persistCalls)
    }


    @Test
    fun `force refresh routes through force align port`() {
        val persistence = InMemoryPersistence()
        val manager = LocalSettingManager(persistence, RecordingLauncherApplier())
        var aligned = 0
        val vm = SettingsViewModel(
            readerPreferences = manager,
            cacheNotificationPreferences = manager,
            appearancePreferences = manager,
            securityPreferences = manager,
            dohPreferences = manager,
            apiEndpointPreference = manager,
            contentLanguagePreferences = manager,
            miscSettings = manager,
            localSettingManager = manager, favoriteSyncRequester = FakeSyncRequester(),
            favoriteForceAlign = com.par9uet.jm.core.model.FavoriteForceAlign { aligned++ },
            localModeSettings = FakeLocalModeSettings(),
            toastManager = com.par9uet.jm.core.ToastManager(),
        )

        vm.requestFavoriteForceRefresh()
        scheduler.runCurrent()

        org.junit.Assert.assertEquals(1, aligned)
    }

    private class RecordingLauncherApplier : com.par9uet.jm.launcher.LauncherIdentityApplier {
        override fun apply(disguise: com.par9uet.jm.data.models.LauncherDisguise) = true
    }
}

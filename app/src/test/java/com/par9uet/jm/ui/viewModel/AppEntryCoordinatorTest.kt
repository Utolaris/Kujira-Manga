package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_BOTH
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_PATTERN
import com.par9uet.jm.data.models.LocalSetting
import com.par9uet.jm.favorites.FakeConnectionMode
import com.par9uet.jm.session.SessionReadiness
import com.par9uet.jm.storage.LocalSettingLoadResult
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.LocalSettingPersistence
import com.par9uet.jm.storage.RemoteConfigPreferences
import com.par9uet.jm.storage.StorageWriteResult
import com.par9uet.jm.store.NoOpLauncherIdentityApplier
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppEntryCoordinatorTest {
    private val locked = LocalSetting(
        appLockEnabled = true, appLockPassword = "123456", appLockPasswordLength = 6,
        appLockPattern = "01246", appLockUnlockMode = APP_LOCK_UNLOCK_MODE_BOTH,
        onboardingCompleted = false,
    )
    private var disk: LocalSetting? = locked
    private var writable = true
    private val settings = LocalSettingManager(object : LocalSettingPersistence {
        override fun load() = disk?.let { LocalSettingLoadResult.Success(it) }
            ?: LocalSettingLoadResult.TemporaryUnavailable
        override fun persist(localSetting: LocalSetting): StorageWriteResult {
            if (!writable) return StorageWriteResult.TemporaryUnavailable
            disk = localSetting
            return StorageWriteResult.Success
        }
    }, NoOpLauncherIdentityApplier())

    private fun entry() = AppEntryCoordinator(
        settings,
        object : RemoteConfigPreferences { override val remoteImageHost = MutableStateFlow("") },
        lazy { FakeConnectionMode() },
        ToastManager(),
    )

    @Test fun `lock wins over onboarding and leaving resets even a partial challenge`() = runTest {
        val app = entry()
        val states = mutableListOf<AppEntryState>()
        backgroundScope.launch { app.state.toList(states) }
        runCurrent()
        assertEquals(AppEntryState(AppDestination.PASSWORD, 6), states.single())
        assertFalse(app.submit(AppDestination.PATTERN, "01246"))
        assertFalse(app.submit(AppDestination.PASSWORD, "123455"))
        assertTrue(app.submit(AppDestination.PASSWORD, "123456"))
        runCurrent()
        assertEquals(AppDestination.PATTERN, states.last().destination)
        assertFalse(app.submit(AppDestination.PATTERN, "021"))
        app.leaveForeground()
        assertFalse(app.submit(AppDestination.PATTERN, "01246"))
        assertTrue(app.submit(AppDestination.PASSWORD, "123456"))
        assertTrue(app.submit(AppDestination.PATTERN, "01246"))
        runCurrent()
        assertTrue(states.last().showMain)
        assertFalse(states.last().secureWindow)
        assertTrue(entry().currentState().secureWindow)
        app.leaveForeground()
        assertTrue(app.currentState().secureWindow)
        runCurrent()
        assertEquals(AppDestination.PASSWORD, states.last().destination)
    }

    @Test fun `temporary failure keeps main hidden until restored pattern is accepted`() = runTest {
        disk = null
        settings.reloadSettings()
        val app = entry()
        val states = mutableListOf<AppEntryState>()
        backgroundScope.launch { app.state.toList(states) }
        runCurrent()
        assertEquals(AppDestination.UNAVAILABLE, states.single().destination)
        assertTrue(states.single().secureWindow)
        assertFalse(app.submit(AppDestination.PASSWORD, "123456"))
        disk = locked.copy(appLockUnlockMode = APP_LOCK_UNLOCK_MODE_PATTERN, onboardingCompleted = true)
        app.retrySettings()
        runCurrent()
        assertEquals(listOf(AppDestination.UNAVAILABLE, AppDestination.PATTERN), states.map { it.destination })
        assertTrue(app.submit(AppDestination.PATTERN, "01246"))
        assertTrue(app.currentState().showMain)
    }

    @Test fun `onboarding activates credentials only on confirmed completion and never flashes main`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            disk = LocalSetting()
            settings.reloadSettings()
            val app = entry()
            val states = mutableListOf<AppEntryState>()
            backgroundScope.launch { app.state.toList(states) }
            val setup = OnboardingViewModel(settings, settings, ToastManager(), MutableStateFlow(SessionReadiness.Unauthenticated))
            setup.requestAppLock(true)
            assertTrue(setup.lockRequested.value)
            assertFalse(setup.appLock.value.hasCredential)
            assertTrue(setup.setOnboardingPassword("1234"))
            assertTrue(setup.setOnboardingPattern("01246"))
            runCurrent()
            assertEquals(APP_LOCK_UNLOCK_MODE_BOTH, setup.appLock.value.unlockMode)
            assertFalse(settings.appLock.value.enabled)
            writable = false
            setup.completeOnboarding()
            runCurrent()
            assertEquals(AppDestination.WELCOME, app.currentState().destination)
            writable = true
            setup.completeOnboarding()
            runCurrent()
            assertEquals(listOf(AppDestination.WELCOME, AppDestination.PASSWORD), states.map { it.destination })
            assertTrue(disk!!.onboardingCompleted)
            assertTrue(app.submit(AppDestination.PASSWORD, "1234"))
            assertTrue(app.submit(AppDestination.PATTERN, "01246"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `welcome and warning follow saved decisions without persisting a one-time dismissal`() {
        disk = LocalSetting()
        settings.reloadSettings()
        val app = entry()
        assertEquals(AppDestination.WELCOME, app.currentState().destination)
        settings.completeOnboarding(enableAppLock = false)
        assertTrue(app.currentState().showWarning)
        app.dismissWarning(false)
        assertFalse(app.currentState().showWarning)
        assertTrue(entry().currentState().showWarning)
        app.dismissWarning(true)
        assertFalse(entry().currentState().showWarning)
    }
}

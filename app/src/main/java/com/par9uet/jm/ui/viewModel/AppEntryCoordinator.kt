package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_BOTH
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_PATTERN
import com.par9uet.jm.storage.AppLockState
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.RemoteConfigPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class AppDestination { UNAVAILABLE, WELCOME, PASSWORD, PATTERN, MAIN }

internal data class AppEntryState(
    val destination: AppDestination,
    val passwordLength: Int = 4,
    val showWarning: Boolean = false,
) {
    val showMain get() = destination == AppDestination.MAIN
    val secureWindow get() = destination == AppDestination.UNAVAILABLE ||
        destination == AppDestination.PASSWORD || destination == AppDestination.PATTERN
}

/** Per-composition L2 state. Neither an unlocked session nor a half-finished challenge survives recreation. */
internal class AppEntryCoordinator(
    private val settings: LocalSettingManager,
    images: RemoteConfigPreferences,
    private val mode: Lazy<ConnectionModeStatus>,
    private val toast: ToastManager,
) {
    private enum class Access { LOCKED, PASSWORD_ACCEPTED, UNLOCKED }
    private val access = MutableStateFlow(Access.LOCKED)
    private val dismissed = MutableStateFlow(settings.nsfwWarningDismissed.value)
    private var localModeNoticeShown = false

    val misc = settings.misc
    val remoteImageHost = images.remoteImageHost
    // Re-read the current snapshot: a settings retry can change the lock and the blocked flag together.
    val state = combine(
        settings.securityLoadBlocked, settings.appLock, settings.onboardingCompleted,
        settings.nsfwWarningDismissed, access, dismissed,
    ) { currentState() }.distinctUntilChanged()

    fun currentState(): AppEntryState = resolve(
        settings.securityLoadBlocked.value, settings.appLock.value, settings.onboardingCompleted.value, access.value,
        !settings.nsfwWarningDismissed.value && !dismissed.value,
    )

    private fun resolve(
        blocked: Boolean,
        lock: AppLockState,
        onboarded: Boolean,
        step: Access,
        warn: Boolean,
    ): AppEntryState {
        if (blocked) return AppEntryState(AppDestination.UNAVAILABLE)
        if (lock.enabled && step != Access.UNLOCKED) {
            val pattern = lock.unlockMode == APP_LOCK_UNLOCK_MODE_PATTERN ||
                (lock.unlockMode == APP_LOCK_UNLOCK_MODE_BOTH && step == Access.PASSWORD_ACCEPTED)
            return if (pattern) AppEntryState(AppDestination.PATTERN)
            else AppEntryState(AppDestination.PASSWORD, lock.passwordLength)
        }
        if (!lock.enabled && !onboarded) return AppEntryState(AppDestination.WELCOME)
        return AppEntryState(AppDestination.MAIN, showWarning = warn)
    }

    fun leaveForeground() {
        access.value = Access.LOCKED
    }

    fun submit(step: AppDestination, value: String): Boolean {
        if (value.isEmpty() || currentState().destination != step) return false
        val lock = settings.appLock.value
        when (step) {
            AppDestination.PASSWORD -> {
                if (value != lock.password) return false
                access.value = if (lock.unlockMode == APP_LOCK_UNLOCK_MODE_BOTH) Access.PASSWORD_ACCEPTED
                else Access.UNLOCKED
            }
            AppDestination.PATTERN -> {
                if (value != lock.pattern) return false
                access.value = Access.UNLOCKED
            }
            else -> return false
        }
        return true
    }

    fun retrySettings() {
        access.value = Access.LOCKED
        settings.reloadSettings()
    }

    fun onMainVisible() {
        if (!localModeNoticeShown && mode.value.isLocalMode) {
            localModeNoticeShown = true
            toast.showAsync("当前处于本地收藏模式")
        }
    }

    fun dismissWarning(remember: Boolean) {
        if (remember) settings.dismissNsfwWarning()
        dismissed.value = true
    }

    fun seedTabletLayout(detected: Boolean) = settings.seedTabletLayoutEnabled(detected)
    fun setTabletLayout(enabled: Boolean) = settings.setTabletLayoutEnabled(enabled)
}

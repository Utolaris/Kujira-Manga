package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.storage.AppLockState
import com.par9uet.jm.storage.AppSecurityEditor
import com.par9uet.jm.storage.AppSecurityPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Settings and onboarding only render the configured methods, never their saved values. */
internal data class AppLockOptions(
    val enabled: Boolean,
    val hasPassword: Boolean,
    val hasPattern: Boolean,
    val passwordLength: Int,
    val unlockMode: String,
) {
    val hasCredential get() = hasPassword || hasPattern
}

private fun AppLockState.options() =
    AppLockOptions(enabled, hasPassword, hasPattern, passwordLength, unlockMode)

internal fun AppSecurityPreferences.lockOptions(scope: CoroutineScope): StateFlow<AppLockOptions> =
    appLock.map { it.options() }.stateIn(scope, SharingStarted.Eagerly, appLock.value.options())

/** L2：应用锁设置；失败提示由 VM 统一发 Toast，Screen 只渲染与提交。 */
class AppLockSettingViewModel(
    appSecurityPreferences: AppSecurityPreferences,
    private val appSecurityEditor: AppSecurityEditor,
    private val toastManager: ToastManager,
) : ViewModel() {
    internal val appLock = appSecurityPreferences.lockOptions(viewModelScope)

    fun setPassword(password: String, length: Int): Boolean =
        if (appSecurityEditor.setPassword(password, length)) true
        else fail()

    fun setPattern(pattern: String): Boolean =
        if (appSecurityEditor.setPattern(pattern)) true else fail()

    fun removePassword(): Boolean =
        if (appSecurityEditor.removePassword()) true else fail()

    fun removePattern(): Boolean =
        if (appSecurityEditor.removePattern()) true else fail()

    fun selectUnlockMode(mode: String): Boolean =
        if (appSecurityEditor.selectUnlockMode(mode)) true else fail()

    fun setAppLockEnabled(enabled: Boolean): Boolean =
        if (appSecurityEditor.setAppLockEnabled(enabled)) true else fail()

    fun disableAndClearAppLock(): Boolean =
        if (appSecurityEditor.disableAndClearAppLock()) true else fail()

    private fun fail(): Boolean {
        toastManager.showAsync("应用锁设置保存失败，请重试")
        return false
    }
}

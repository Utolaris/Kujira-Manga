package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.session.SessionReadiness
import com.par9uet.jm.storage.AppSecurityEditor
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.MiscSettingsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * L2：首次启动引导。完成标记、剪贴板开关、应用锁迁移与登录态都在此判定；
 * Screen 只负责步骤 UI 与事件提交。
 */
class OnboardingViewModel(
    private val localSettingManager: LocalSettingManager,
    private val appSecurityEditor: AppSecurityEditor,
    private val toastManager: ToastManager,
    authState: StateFlow<SessionReadiness>,
) : ViewModel() {
    internal val appLock = localSettingManager.lockOptions(viewModelScope)
    // The switch opens credential setup. Activating the lock earlier would hide onboarding.
    private val _lockRequested = MutableStateFlow(localSettingManager.appLock.value.enabled)
    val lockRequested = _lockRequested.asStateFlow()
    val misc: StateFlow<MiscSettingsState> = localSettingManager.misc
    val isSignedIn: StateFlow<Boolean> = authState
        .map { it != SessionReadiness.Unauthenticated }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            authState.value != SessionReadiness.Unauthenticated,
        )

    fun completeOnboarding() {
        if (!localSettingManager.completeOnboarding(_lockRequested.value)) {
            toastManager.showAsync("设置保存失败，请重试")
        }
    }

    fun setClipboardAutoDetect(enabled: Boolean): Boolean {
        if (localSettingManager.updateClipboardAutoDetectEnabled(enabled)) return true
        toastManager.showAsync("设置保存失败，请重试")
        return false
    }

    fun requestAppLock(requested: Boolean) {
        val current = localSettingManager.appLock.value
        if (!requested && current.enabled) {
            toastManager.showAsync("已启用应用锁，引导中不能直接关闭，请先解锁后在设置中修改")
            return
        }
        if (!requested && current.hasCredential && !confirm(appSecurityEditor.disableAndClearAppLock())) return
        _lockRequested.value = requested
    }

    fun setOnboardingPassword(password: String): Boolean =
        confirm(appSecurityEditor.setPassword(password, password.length))

    fun setOnboardingPattern(pattern: String): Boolean = confirm(appSecurityEditor.setPattern(pattern))

    fun selectOnboardingUnlockMode(mode: String) {
        confirm(appSecurityEditor.selectUnlockMode(mode))
    }

    private fun confirm(saved: Boolean): Boolean {
        if (!saved) toastManager.showAsync("应用锁设置保存失败，请重试")
        return saved
    }
}

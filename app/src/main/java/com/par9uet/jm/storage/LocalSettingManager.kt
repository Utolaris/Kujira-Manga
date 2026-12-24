package com.par9uet.jm.storage
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_BOTH
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_PASSWORD
import com.par9uet.jm.data.models.APP_LOCK_UNLOCK_MODE_PATTERN
import com.par9uet.jm.data.models.BlockedTagTemplate
import com.par9uet.jm.data.models.COLOR_PALETTE_PRESET_CUSTOM
import com.par9uet.jm.data.models.LauncherDisguise
import com.par9uet.jm.data.models.LocalSetting
import com.par9uet.jm.data.models.DEFAULT_COMMENT_FILTER_KEYWORDS
import com.par9uet.jm.contentfilter.normalizeCommentKeywords
import com.par9uet.jm.data.models.coerceApiEndpoint
import com.par9uet.jm.data.models.coerceAppLanguage
import com.par9uet.jm.storage.LocalSettingPersistence
import com.par9uet.jm.contentfilter.flattenBlockedTagTemplates
import com.par9uet.jm.launcher.LauncherIdentityApplier
import com.par9uet.jm.utils.log
import com.par9uet.jm.contentfilter.normalizeBlockedTagList
import com.par9uet.jm.contentfilter.normalizeBlockedTagTemplates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.par9uet.jm.data.models.GlassAppearance
import com.par9uet.jm.data.models.GlassEffect
import com.par9uet.jm.data.models.MinSoftGlassLevel
import com.par9uet.jm.data.models.MaxSoftGlassLevel

/**
 * Single writer for [LocalSetting]. The DTO stays the one persistence model (one encrypted
 * JSON document, existing migrations and backup compatibility); features consume the narrow
 * projections below instead of observing the whole persistence object.
 */
class LocalSettingManager(
    private val persistence: LocalSettingPersistence,
    private val launcherDisguiseApplier: LauncherIdentityApplier,
) : ContentPreferences,
    CoverCachePreferences,
    BlockedTagTemplatePreferences,
    RecommendationPreferences,
    ReaderPreferences,
    AppExperiencePreferences,
    LocalSettingSnapshotProvider,
    CacheNotificationPreferences,
    MiscSettingsPreferences,
    AppSecurityPreferences,
    AppSecurityEditor,
    DohPreferences,
    DohPreferencesEditor,
    AppearancePreferences,
    AppearanceEditor,
    ApiEndpointPreference,
    ContentLanguagePreferences,
    ConnectionModePreferences,
    ConnectionModeEditor {
    private val _localSettingState = MutableStateFlow(LocalSetting())
    private val _securityLoadBlocked = MutableStateFlow(false)
    val securityLoadBlocked = _securityLoadBlocked.asStateFlow()
    private val updateListeners = mutableListOf<(LocalSetting) -> Unit>()

    override val blockedTags = _projectingState { it.blockedTagList }
    override val blockedCommentKeywords = _projectingState {
        normalizeCommentKeywords(it.blockedCommentKeywordList ?: DEFAULT_COMMENT_FILTER_KEYWORDS)
    }
    override val blockedTagTemplates = _projectingState { it.blockedTagTemplateList }
    override val preferenceRecommendEnabled = _projectingState { it.preferenceRecommendEnabled }
    override val readMode = _projectingState { it.readMode }
    override val readTapMode = _projectingState { it.readTapMode }
    override val prefetchCount = _projectingState { it.prefetchCount }
    // A single onboarding commit can enable the lock and leave the welcome screen.
    // Publish the lock first so a collector can never see an unlocked main screen in between.
    override val appLock = _projectingState(::toAppLockState)
    override val onboardingCompleted = _projectingState { it.onboardingCompleted }
    override val nsfwWarningDismissed = _projectingState { it.nsfwWarningDismissed }
    override val cacheNotification = _projectingState(::toCacheNotificationSetting)
    override val misc = _projectingState(::toMiscSettingsState)
    override val doh = _projectingState(::toDohSettingsState)

    override val theme = _projectingState { it.theme }
    override val launcherDisguiseId = _projectingState { it.launcherDisguise }
    override val colorPalette = _projectingState(::toColorPaletteState)
    override val glassBlurLevel = _projectingState { it.glassBlurLevel.coerceIn(0, 100) }
    override val glassAppearance = _projectingState {
        GlassAppearance(GlassEffect.fromId(it.glassEffect), it.glassBlurLevel.coerceIn(0, 100),
            it.softGlassLevel.coerceIn(MinSoftGlassLevel, MaxSoftGlassLevel))
    }
    override val editor: AppearanceEditor get() = this
    override val apiEndpoint = _projectingState { coerceApiEndpoint(it.api) }
    override val appLanguage = _projectingState { coerceAppLanguage(it.appLanguage) }
    override val localModeAccountIds = _projectingState { it.localModeAccountIds.orEmpty() }
    override val localModeEnteredAtByAccount = _projectingState { it.localModeEnteredAtByAccount.orEmpty() }

    private fun <T> _projectingState(selector: (LocalSetting) -> T): MutableStateFlow<T> {
        val flow = MutableStateFlow(selector(_localSettingState.value))
        updateListeners += { flow.value = selector(it) }
        return flow
    }

    init {
        ensureLoaded()
    }

    /** Re-reads after a temporary Keystore/storage outage. Safe to call from UI retry. */
    fun reloadSettings() {
        ensureLoaded()
    }

    /** Complete setup and activate a configured lock in the same confirmed write. */
    fun completeOnboarding(enableAppLock: Boolean) = updateSetting {
        it.copy(
            onboardingCompleted = true,
            appLockEnabled = it.appLockEnabled || (enableAppLock && it.hasLockCredential()),
        )
    }

    fun updateClipboardAutoDetectEnabled(enabled: Boolean) =
        updateSetting { it.copy(clipboardAutoDetectEnabled = enabled) }

    override fun setLocalModeEnabled(accountId: Int, enabled: Boolean): Boolean {
        if (accountId <= 0) return false
        return updateSetting { current ->
            current.copy(
                localModeAccountIds = if (enabled) {
                    (current.localModeAccountIds.orEmpty() + accountId).distinct()
                } else {
                    current.localModeAccountIds.orEmpty() - accountId
                },
                localModeEnteredAtByAccount = if (enabled) {
                    current.localModeEnteredAtByAccount.orEmpty() + (accountId to System.currentTimeMillis())
                } else {
                    current.localModeEnteredAtByAccount.orEmpty() - accountId
                },
            )
        }
    }

    override fun nightLocalModePromptDate(): String =
        _localSettingState.value.nightLocalModePromptDate.orEmpty()

    override fun setNightLocalModePromptDate(date: String): Boolean =
        updateSetting { it.copy(nightLocalModePromptDate = date) }

    @Synchronized
    fun consumeFavoriteFolderHint(): Boolean {
        if (_securityLoadBlocked.value) ensureLoaded()
        if (_securityLoadBlocked.value || _localSettingState.value.favoriteFolderHintShown) return false
        return updateSetting { it.copy(favoriteFolderHintShown = true) }
    }

    fun lastAutoSignInDate(accountId: Int): String =
        if (accountId <= 0) "" else _localSettingState.value.lastAutoSignInDateByAccount.orEmpty()[accountId].orEmpty()

    fun markAutoSignInDate(accountId: Int, date: String): Boolean {
        if (accountId <= 0 || date.isBlank()) return false
        return updateSetting { current ->
            current.copy(
                lastAutoSignInDateByAccount = current.lastAutoSignInDateByAccount.orEmpty() + (accountId to date),
            )
        }
    }

    /** 冷启动静默检查更新开关；检查失败由协调器静默吞掉，不弹错。 */
    fun setAutoCheckUpdateEnabled(enabled: Boolean) =
        updateSetting { it.copy(autoCheckUpdateEnabled = enabled) }

    fun currentAutoCheckUpdateEnabled(): Boolean =
        _localSettingState.value.autoCheckUpdateEnabled

    fun setApiEndpoint(url: String) = updateSetting { it.copy(api = coerceApiEndpoint(url)) }

    /**
     * 服务端内容语言（内置 API 的 `lang` 参数）。写前先收口到合法取值，
     * 非法值直接落成默认而不是写坏。
     *
     * 注意：**不会影响已经加载过的列表** —— 服务端返回的内容文案按请求时刻的 `lang` 决定，
     * 已是旧语言的数据仍留在内存 / 分页缓存里，直到页面重建。这一点与官方不同：
     * 官方切换语言时会 `CLEAR_MAIN_LIST` 并重拉，本项目暂未接这套失效逻辑。
     */
    fun updateAppLanguage(language: String) =
        updateSetting { it.copy(appLanguage = coerceAppLanguage(language)) }

    /** 用户在设置里显式切换平板布局；切换后不再随窗口宽度变化。 */
    fun setTabletLayoutEnabled(enabled: Boolean) =
        updateSetting { it.copy(tabletLayoutEnabled = enabled) }

    /**
     * 用户在设置里显式切换导航按钮可见性；写入后不再跟随平板布局默认值。
     * @see MiscSettingsState.hideNavigationButtons
     */
    fun setHideNavigationButtons(hidden: Boolean) =
        updateSetting { it.copy(hideNavigationButtons = hidden) }

    fun seedTabletLayoutEnabled(detected: Boolean): Boolean {
        if (_localSettingState.value.tabletLayoutEnabled != null) return true
        return updateSetting { it.copy(tabletLayoutEnabled = detected) }
    }

    fun updateLauncherDisguise(launcherDisguise: String) {
        val disguise = LauncherDisguise.fromId(launcherDisguise)
        val previous = _localSettingState.value.launcherDisguise
        // Switch the alias first: the stored value has to describe the entry that is actually
        // installed, so a failed switch keeps both the current entry and the current setting.
        if (!launcherDisguiseApplier.apply(disguise)) {
            log("桌面图标入口未切换，保留当前入口：${disguise.id}")
            return
        }
        if (!updateSetting { it.copy(launcherDisguise = disguise.id) }) {
            // Persist failed after the alias already switched: restore the previous entry so
            // runtime state and the durable setting stay aligned.
            launcherDisguiseApplier.apply(LauncherDisguise.fromId(previous))
        }
    }

    fun dismissNsfwWarning() =
        updateSetting { it.copy(nsfwWarningDismissed = true) }

    fun applyTheme(theme: String) =
        updateSetting { it.copy(theme = theme) }

    fun setPrefetchCount(count: Int) =
        updateSetting { it.copy(prefetchCount = count.coerceIn(0, 6)) }

    fun setReadMode(mode: String) =
        updateSetting { it.copy(readMode = mode) }

    /** 缓存控制：总预算（MB）。 */
    override val cacheBudgetMb = _projectingState {
        com.par9uet.jm.cache.CacheBudget.coerceTotalMb(it.cacheBudgetMb)
    }

    /** 下载漫画是否不受缓存总配额限制。 */
    override val downloadExemptFromCacheLimit = _projectingState { it.downloadExemptFromCacheLimit }

    fun setCacheBudgetMb(mb: Int) =
        updateSetting { it.copy(cacheBudgetMb = com.par9uet.jm.cache.CacheBudget.coerceTotalMb(mb)) }

    fun setDownloadExemptFromCacheLimit(exempt: Boolean) =
        updateSetting { it.copy(downloadExemptFromCacheLimit = exempt) }

    // ---- Content preferences (blocked tags / templates / home exclusions) ----

    fun addCommentFilterKeyword(keyword: String): Boolean {
        if (keyword.isBlank()) return false
        return updateSetting { setting ->
            setting.copy(blockedCommentKeywordList = normalizeCommentKeywords(
                (setting.blockedCommentKeywordList ?: DEFAULT_COMMENT_FILTER_KEYWORDS) + keyword,
            ))
        }
    }

    fun removeCommentFilterKeyword(keyword: String): Boolean = updateSetting { setting ->
        setting.copy(blockedCommentKeywordList =
            normalizeCommentKeywords(setting.blockedCommentKeywordList ?: DEFAULT_COMMENT_FILTER_KEYWORDS)
                .filterNot { it.equals(keyword.trim(), ignoreCase = true) })
    }

    fun saveBlockedTagTemplate(index: Int?, name: String, tags: List<String>): Boolean {
        val normalizedTags = normalizeBlockedTagList(tags)
        if (normalizedTags.isEmpty()) return false
        val template = BlockedTagTemplate(
            name = name.trim().ifBlank { "排除模板" },
            tagList = normalizedTags
        )
        return updateSetting { setting ->
            val mutable = setting.blockedTagTemplateList.toMutableList()
            if (index != null && index in mutable.indices) {
                mutable[index] = template
            } else {
                mutable += template
            }
            setting.withBlockedTagTemplates(mutable)
        }
    }

    fun removeBlockedTagTemplate(index: Int) =
        updateSetting { setting ->
            if (index !in setting.blockedTagTemplateList.indices) {
                setting
            } else {
                setting.withBlockedTagTemplates(
                    setting.blockedTagTemplateList.filterIndexed { i, _ -> i != index }
                )
            }
        }

    // ---- Appearance / palette: compound transitions ----

    /**
     * Selecting a real preset clears any custom color overrides in the same transition. CUSTOM is
     * not a selectable preset: entering it only happens through [applyCustomColors], so this call
     * keeps existing custom values instead of destroying them.
     */
    override fun selectColorPreset(presetId: String) {
        updateSetting { current ->
            if (presetId == COLOR_PALETTE_PRESET_CUSTOM || presetId == current.colorPalettePreset) {
                current
            } else {
                current.copy(
                    colorPalettePreset = presetId,
                    customColorPrimary = null,
                    customColorSecondary = null,
                    customColorTertiary = null,
                    customColorError = null,
                )
            }
        }
    }

    override fun setGlassEffect(effect: GlassEffect): Boolean =
        updateSetting { it.copy(glassEffect = effect.id) }

    override fun setSoftGlassLevel(level: Int): Boolean =
        updateSetting { it.copy(softGlassLevel = level.coerceIn(MinSoftGlassLevel, MaxSoftGlassLevel)) }

    override fun setGlassBlurLevel(level: Int) {
        updateSetting { it.copy(glassBlurLevel = level.coerceIn(0, 100)) }
    }

    /** Confirming a custom color switches the palette to custom in the same transition. */
    override fun applyCustomColors(primary: String?, secondary: String?, tertiary: String?, error: String?) {
        updateSetting {
            val hasAnyCustomColor = primary != null || secondary != null ||
                tertiary != null || error != null
            it.copy(
                colorPalettePreset = if (hasAnyCustomColor) COLOR_PALETTE_PRESET_CUSTOM
                else it.colorPalettePreset,
                customColorPrimary = primary,
                customColorSecondary = secondary,
                customColorTertiary = tertiary,
                customColorError = error,
            )
        }
    }

    /** One confirm on the grid dialog updates all five page columns together. */
    fun applyGridColumns(home: Int, collect: Int, download: Int, history: Int, search: Int) =
        updateSetting {
            it.copy(
                homeGridColumns = home.coerceIn(0, 6),
                collectGridColumns = collect.coerceIn(0, 6),
                downloadGridColumns = download.coerceIn(0, 6),
                historyGridColumns = history.coerceIn(0, 6),
                searchGridColumns = search.coerceIn(0, 6),
            )
        }

    /** One selection from the notification dialog derives show/showName together. */
    fun applyNotificationSetting(show: Boolean, showName: Boolean) = updateSetting {
        // Showing the comic name requires the notification itself to be enabled.
        it.copy(
            showComicCacheNotification = show,
            showComicCacheNotificationName = show && showName,
        )
    }

    /**
     * Applies a backup's [LocalSetting]. Backups strip app-lock credentials, so this device
     * keeps its own app lock. Launcher alias switch runs *before* the write so the stored
     * value describes the installed entry; a failed write switches the alias back.
     * Onboarding is preserved when this device already finished setup or has an enabled lock:
     * a restored file that omits the field (or writes false) must not reopen the
     * lock-resetting onboarding path.
     */
    fun applyLocalSetting(setting: LocalSetting) {
        val current = _localSettingState.value
        val previousLauncherDisguise = current.launcherDisguise
        val requestedLauncherDisguise = LauncherDisguise.fromId(setting.launcherDisguise)
        // Never store a disguise whose alias did not switch, otherwise the next launch would
        // reassert a launcher entry this device never managed to install.
        val launcherDisguise = if (requestedLauncherDisguise.id == previousLauncherDisguise ||
            launcherDisguiseApplier.apply(requestedLauncherDisguise)
        ) {
            requestedLauncherDisguise.id
        } else {
            log("桌面图标入口未切换，保留当前入口：${requestedLauncherDisguise.id}")
            previousLauncherDisguise
        }
        // A lock always implies setup is far enough along that onboarding must stay closed.
        val onboardingCompleted = when {
            current.appLockEnabled -> true
            current.onboardingCompleted -> true
            else -> setting.onboardingCompleted
        }
        if (!updateSetting {
            setting.copy(
                launcherDisguise = launcherDisguise,
                appLockEnabled = current.appLockEnabled,
                appLockPassword = current.appLockPassword,
                appLockPasswordLength = current.appLockPasswordLength,
                appLockPattern = current.appLockPattern,
                appLockUnlockMode = current.appLockUnlockMode,
                onboardingCompleted = onboardingCompleted,
                lastAutoSignInDateByAccount = current.lastAutoSignInDateByAccount,
                favoriteFolderHintShown = current.favoriteFolderHintShown || setting.favoriteFolderHintShown,
            )
        }) {
            // Persist failed after a successful alias switch: restore the previous entry.
            if (launcherDisguise != previousLauncherDisguise) {
                launcherDisguiseApplier.apply(LauncherDisguise.fromId(previousLauncherDisguise))
            }
        }
    }

    /** PackageManager IPC only affects icons and must stay off the first-screen path. */
    fun applyLauncherDisguiseIfNeeded() {
        launcherDisguiseApplier.apply(LauncherDisguise.fromId(_localSettingState.value.launcherDisguise))
    }

    fun currentAutoSignInEnabled(): Boolean = _localSettingState.value.autoSignInEnabled

    override fun currentLocalSettingSnapshot(): LocalSetting = _localSettingState.value

    // ---- AppSecurityEditor: one transition per user action ----

    override fun setPassword(password: String, length: Int) = updateSetting {
        it.copy(
            appLockPassword = password,
            appLockPasswordLength = length.coerceIn(4, 8),
            appLockUnlockMode = if (it.appLockPattern.isNotEmpty()) {
                APP_LOCK_UNLOCK_MODE_BOTH
            } else {
                APP_LOCK_UNLOCK_MODE_PASSWORD
            },
        )
    }

    override fun removePassword() = updateSetting {
        it.copy(
            appLockPassword = "",
            appLockUnlockMode = if (it.appLockPattern.isNotEmpty()) {
                APP_LOCK_UNLOCK_MODE_PATTERN
            } else {
                APP_LOCK_UNLOCK_MODE_PASSWORD
            },
            appLockEnabled = if (it.appLockPattern.isNotEmpty()) it.appLockEnabled else false,
        )
    }

    override fun setPattern(pattern: String) = updateSetting {
        it.copy(
            appLockPattern = pattern,
            appLockUnlockMode = if (it.appLockPassword.isNotEmpty()) {
                APP_LOCK_UNLOCK_MODE_BOTH
            } else {
                APP_LOCK_UNLOCK_MODE_PATTERN
            },
        )
    }

    override fun removePattern() = updateSetting {
        it.copy(
            appLockPattern = "",
            appLockUnlockMode = if (it.appLockPassword.isNotEmpty()) {
                APP_LOCK_UNLOCK_MODE_PASSWORD
            } else {
                APP_LOCK_UNLOCK_MODE_PATTERN
            },
            appLockEnabled = if (it.appLockPassword.isNotEmpty()) it.appLockEnabled else false,
        )
    }

    private fun LocalSetting.hasLockCredential() =
        appLockPassword.isNotEmpty() || appLockPattern.isNotEmpty()

    override fun setAppLockEnabled(enabled: Boolean) = updateSetting {
        // Without at least one credential there is nothing to unlock with; keep the lock off.
        it.copy(appLockEnabled = enabled && it.hasLockCredential())
    }

    override fun disableAndClearAppLock() = updateSetting {
        it.copy(
            appLockEnabled = false,
            appLockPassword = "",
            appLockPattern = "",
            appLockUnlockMode = APP_LOCK_UNLOCK_MODE_PASSWORD,
        )
    }

    override fun selectUnlockMode(mode: String) = updateSetting {
        // BOTH requires both credentials; a mode without its credential falls back to the
        // one that exists, keeping unlock always possible.
        val validMode = when (mode) {
            APP_LOCK_UNLOCK_MODE_BOTH ->
                if (it.appLockPassword.isNotEmpty() && it.appLockPattern.isNotEmpty()) {
                    APP_LOCK_UNLOCK_MODE_BOTH
                } else if (it.appLockPattern.isNotEmpty()) {
                    APP_LOCK_UNLOCK_MODE_PATTERN
                } else {
                    APP_LOCK_UNLOCK_MODE_PASSWORD
                }
            APP_LOCK_UNLOCK_MODE_PATTERN ->
                if (it.appLockPattern.isNotEmpty()) {
                    APP_LOCK_UNLOCK_MODE_PATTERN
                } else {
                    APP_LOCK_UNLOCK_MODE_PASSWORD
                }
            else ->
                if (it.appLockPassword.isNotEmpty()) {
                    APP_LOCK_UNLOCK_MODE_PASSWORD
                } else {
                    APP_LOCK_UNLOCK_MODE_PATTERN
                }
        }
        it.copy(appLockUnlockMode = validMode)
    }

    // ---- DohPreferencesEditor ----

    override fun persistEnabled(enabled: Boolean) =
        updateSetting { it.copy(dohEnabled = enabled) }

    override fun persistAutoStart(enabled: Boolean) =
        updateSetting { it.copy(dohAutoStart = enabled) }

    override fun persistAutoSelectFastest(enabled: Boolean) =
        updateSetting { it.copy(dohAutoSelectFastest = enabled) }

    override fun persistServer(serverId: String) =
        updateSetting { it.copy(dohServerId = serverId) }

    override fun persistCustomServer(name: String, url: String) = updateSetting {
        it.copy(
            dohServerId = "custom",
            dohCustomServerName = name.trim(),
            dohCustomServerUrl = url.trim(),
        )
    }

    override fun persistUseDeviceCertificates(enabled: Boolean) =
        updateSetting { it.copy(dohUseDeviceCertificates = enabled) }

    override fun persistPreferIpv6(enabled: Boolean) =
        updateSetting { it.copy(dohPreferIpv6 = enabled) }


    // Retain the legacy JSON fields for backup compatibility; both features are now always on.
    private fun enabledDefaults(setting: LocalSetting) =
        setting.copy(autoSignInEnabled = true, preferenceRecommendEnabled = true)

    private fun publish(setting: LocalSetting) {
        val active = enabledDefaults(setting)
        _localSettingState.value = active
        updateListeners.forEach { listener -> listener(active) }
    }

    /**
     * Write-confirmed publish: the in-memory state only advances after persistence succeeds,
     * so a failed disk write never looks like a saved preference (privacy toggles included).
     * @return true only when the new value was persisted.
     */
    @Synchronized
    private fun updateSetting(update: (LocalSetting) -> LocalSetting): Boolean {
        // Fail closed when initial encrypted settings load was blocked: try reloading first
        // so background writes (e.g., auto sign-in date) merge onto the real persisted config
        // instead of overwriting app lock and user preferences with defaults.
        if (_securityLoadBlocked.value) {
            ensureLoaded()
            if (_securityLoadBlocked.value) return false
        }
        val next = enabledDefaults(update(_localSettingState.value))
        return when (persistence.persist(next)) {
            StorageWriteResult.Success -> {
                publish(next)
                true
            }
            StorageWriteResult.TemporaryUnavailable -> false
        }
    }

    @Synchronized
    private fun ensureLoaded() {
        try {
            when (val restored = persistence.load()) {
                is LocalSettingLoadResult.Success -> {
                    publish(restored.value)
                    // A retry can expose the main screen only after the restored lock is published.
                    _securityLoadBlocked.value = false
                }
                is LocalSettingLoadResult.Missing -> {
                    _securityLoadBlocked.value = false
                }
                is LocalSettingLoadResult.TemporaryUnavailable -> {
                    // Fail closed: never treat an unreadable Keystore as “no lock configured”.
                    _securityLoadBlocked.value = true
                    log("本地设置暂时不可读，安全状态未知")
                }
            }
        } catch (error: Throwable) {
            _securityLoadBlocked.value = true
            log("加载本地设置失败：${error.message}")
        }
    }

    private fun toCacheNotificationSetting(setting: LocalSetting) = CacheNotificationSetting(
        show = setting.showComicCacheNotification,
        showName = setting.showComicCacheNotificationName,
    )
    private fun toMiscSettingsState(setting: LocalSetting) = MiscSettingsState(
        clipboardAutoDetectEnabled = setting.clipboardAutoDetectEnabled,
        autoSignInEnabled = setting.autoSignInEnabled,
        autoCheckUpdateEnabled = setting.autoCheckUpdateEnabled,
        gridColumns = GridColumnsSetting(
            home = setting.homeGridColumns,
            collect = setting.collectGridColumns,
            download = setting.downloadGridColumns,
            history = setting.historyGridColumns,
            search = setting.searchGridColumns,
        ),
        tabletLayoutEnabled = setting.tabletLayoutEnabled,
        hideNavigationButtons = setting.hideNavigationButtons,
    )

    private fun toAppLockState(setting: LocalSetting) = AppLockState(
        enabled = setting.appLockEnabled,
        password = setting.appLockPassword,
        passwordLength = setting.appLockPasswordLength,
        pattern = setting.appLockPattern,
        unlockMode = setting.appLockUnlockMode,
    )

    private fun toDohSettingsState(setting: LocalSetting) = DohSettingsState(
        enabled = setting.dohEnabled,
        autoStart = setting.dohAutoStart,
        autoSelectFastest = setting.dohAutoSelectFastest,
        serverId = setting.dohServerId,
        customServerName = setting.dohCustomServerName,
        customServerUrl = setting.dohCustomServerUrl,
        useDeviceCertificates = setting.dohUseDeviceCertificates,
        preferIpv6 = setting.dohPreferIpv6,
    )

    private fun toColorPaletteState(setting: LocalSetting) = ColorPaletteState(
        presetId = setting.colorPalettePreset,
        customPrimary = setting.customColorPrimary,
        customSecondary = setting.customColorSecondary,
        customTertiary = setting.customColorTertiary,
        customError = setting.customColorError,
    )

    private fun LocalSetting.withBlockedTagTemplates(templates: List<BlockedTagTemplate>): LocalSetting {
        val normalizedTemplates = normalizeBlockedTagTemplates(templates)
        return copy(
            blockedTagTemplateList = normalizedTemplates,
            blockedTagList = flattenBlockedTagTemplates(normalizedTemplates)
        )
    }
}

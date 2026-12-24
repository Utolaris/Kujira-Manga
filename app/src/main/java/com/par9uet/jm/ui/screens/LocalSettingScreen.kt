package com.par9uet.jm.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.TabletMac
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Image
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.par9uet.jm.ui.viewModel.ImageSourceViewModel
import org.koin.compose.viewmodel.koinActivityViewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.par9uet.jm.data.models.APP_LANGUAGE_SIMPLIFIED
import com.par9uet.jm.data.models.APP_LANGUAGE_TRADITIONAL
import com.par9uet.jm.data.models.LauncherDisguise
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.viewModel.SettingsUiState
import com.par9uet.jm.ui.components.CommonScaffold
import kotlinx.coroutines.launch
import com.par9uet.jm.ui.glass.GlassModal

internal val appLanguageTextMap = mapOf(
    APP_LANGUAGE_SIMPLIFIED to "简体中文",
    APP_LANGUAGE_TRADITIONAL to "繁體中文",
)
private fun gridColumnsText(columns: Int): String =
    if (columns == 0) "\u81ea\u9002\u5e94" else "$columns \u5217"
@Composable
fun LocalSettingScreen(
    settingsViewModel: com.par9uet.jm.ui.viewModel.SettingsViewModel = org.koin.compose.viewmodel.koinViewModel(),
    cachePathViewModel: com.par9uet.jm.ui.viewModel.CachePathViewModel = org.koin.compose.viewmodel.koinViewModel(),
) {
    val mainNavController = LocalMainNavController.current
    val imageSources: ImageSourceViewModel = koinActivityViewModel()
    val imageSource by imageSources.state.collectAsState()
    val ui by settingsViewModel.uiState.collectAsState()
    val cachePath by cachePathViewModel.state.collectAsState()
    var showCachePathDialog by remember { mutableStateOf(false) }
    val cacheFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        cachePathViewModel.selectDirectory(it)
    }
    val favoriteSyncState by settingsViewModel.favoriteSyncState.collectAsState()
    var settingType by remember { mutableStateOf<SettingType>(SettingType.Api) }
    var isOpenSettingSelectDialog by remember { mutableStateOf(false) }
    var showExitLocalModeConfirm by remember { mutableStateOf(false) }
    var showLocalModeHelp by remember { mutableStateOf(false) }
    var showForceRefreshConfirm by remember { mutableStateOf(false) }
    val isLocalMode by settingsViewModel.isLocalMode.collectAsState()
    val localModeExitStage by settingsViewModel.localModeExitStage.collectAsState()
    val localModeExitFailed by settingsViewModel.localModeExitFailed.collectAsState()
    val isSyncingLocalFavorites by settingsViewModel.isSyncingLocalFavorites.collectAsState()

    fun openSetting(type: SettingType) {
        settingType = type
        isOpenSettingSelectDialog = true
    }

    // 应用锁状态文本由 SettingsUiState 从窄状态推导。
    val appLockStatusText = ui.appLockSummaryText()

    CommonScaffold(
        title = "\u8bbe\u7f6e",
        overlayContent = {
            SettingSelectDialogContent(
                visible = isOpenSettingSelectDialog,
                settingType = settingType,
                ui = ui,
                settingsViewModel = settingsViewModel,
                onDismiss = { isOpenSettingSelectDialog = false }
            )
            GlassConfirmDialog(
                visible = showForceRefreshConfirm,
                title = "强制刷新收藏夹",
                message = "如果您认为收藏夹内容存在异常，可以执行此流程，这将会强制让收藏夹和远端对齐，本地的尚未同步的收藏漫画可能丢失。使用此功能将关闭本地收藏模式。",
                confirmText = "执行",
                dismissText = "取消",
                onConfirm = {
                    showForceRefreshConfirm = false
                    settingsViewModel.requestFavoriteForceRefresh()
                },
                onDismiss = { showForceRefreshConfirm = false },
                surfaceId = "force-refresh-favorites-confirm",
            )
            LocalModeHelpDialog(
                visible = showLocalModeHelp,
                onConfirm = {
                    showLocalModeHelp = false
                    settingsViewModel.enterLocalMode()
                },
                onDismiss = { showLocalModeHelp = false },
            )
            GlassConfirmDialog(
                visible = showExitLocalModeConfirm,
                title = "切换到网络模式",
                message = "将结束本地收藏模式，重新登录并同步本地收藏。同步期间可退出设置或将应用放到后台，但暂时不能修改收藏夹；完成后才切换到网络模式。本地收藏模式期间的历史观看会被远端覆盖。",
                confirmText = "开始同步",
                onConfirm = {
                    showExitLocalModeConfirm = false
                    settingsViewModel.requestLocalModeExit()
                },
                onDismiss = { showExitLocalModeConfirm = false },
                surfaceId = "exit-local-mode-confirm",
            )
            LaunchedEffect(localModeExitFailed) {
                if (localModeExitFailed) showExitLocalModeConfirm = false
            }
            GlassModal(
                visible = showCachePathDialog,
                onDismissRequest = { showCachePathDialog = false },
                modifier = Modifier.settingsDialogWidth(),
                surfaceId = "cache-path-dialog",
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("缓存路径", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "自定义缓存路径在部分手机上可能导致你的漫画被系统识别为照片，从而出现在相册中",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text("选择新位置后会迁移已有漫画缓存。迁移完成前继续使用原路径，可切换到后台并通过通知查看进度。")
                    if (cachePath.active) {
                        LinearProgressIndicator(progress = { cachePath.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    if (cachePath.message.isNotBlank()) Text(cachePath.message)
                    TextButton(enabled = !cachePath.active, onClick = {
                        cacheFolderLauncher.launch(null)
                    }) { Text("自定义路径") }
                    TextButton(enabled = !cachePath.active, onClick = cachePathViewModel::useDefaultDirectory) {
                        Text("默认路径")
                    }
                    TextButton(onClick = { showCachePathDialog = false }) {
                        Text(if (cachePath.active) "后台运行" else "关闭")
                    }
                }
            }
        },
    ) { topContentPadding, bottomContentPadding ->
        LazyColumn(
            state = com.par9uet.jm.ui.interaction.rememberRestoringListState(
                com.par9uet.jm.ui.models.ListPositionKeyLocalSettings,
            ),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = settingsPageHorizontalPadding,
                end = settingsPageHorizontalPadding,
                top = topContentPadding + 16.dp,
                bottom = bottomContentPadding + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                LocalSettingsSection(title = "\u663e\u793a") {
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Palette,
                        title = "\u8c03\u8272\u677f",
                        value = when (ui.colorPalette.presetId) {
                            "custom" -> "\u81ea\u5b9a\u4e49"
                            "monet" -> "\u81ea\u52a8\u53d6\u8272"
                            else -> "\u9884\u8bbe\u65b9\u6848"
                        }
                    ) {
                        mainNavController.navigate("colorPalette")
                    }
                    SettingsNavigationRow(Icons.Rounded.Image, "\u56fe\u6807\u4f2a\u88c5", LauncherDisguise.fromId(ui.launcherDisguiseId).label) {
                        openSetting(SettingType.LauncherDisguise)
                    }
                    LocalSettingsSwitchRow(
                        icon = Icons.Rounded.TabletMac,
                        title = "\u5e73\u677f\u6a21\u5f0f",
                        value = ui.tabletLayoutEnabled == true,
                        onCheckedChange = settingsViewModel::setTabletLayoutEnabled
                    )
                    // null = 未显式设置：跟随平板布局开关（平板默认隐藏，手机默认显示）。
                    LocalSettingsSwitchRow(
                        icon = Icons.Rounded.Navigation,
                        title = "隐藏导航按钮",
                        value = ui.hideNavigationButtons ?: (ui.tabletLayoutEnabled == true),
                        onCheckedChange = settingsViewModel::setHideNavigationButtons
                    )
                    SettingsNavigationRow(
                        Icons.Rounded.GridView,
                        "\u7f51\u683c\u5217\u6570",
                        "\u9996\u9875 ${gridColumnsText(ui.gridColumns.home)} \u00b7 \u6536\u85cf ${gridColumnsText(ui.gridColumns.collect)} \u00b7 \u7f13\u5b58 ${gridColumnsText(ui.gridColumns.download)} \u00b7 \u5386\u53f2 ${gridColumnsText(ui.gridColumns.history)} \u00b7 \u641c\u7d22 ${gridColumnsText(ui.gridColumns.search)}"
                    ) {
                        openSetting(SettingType.AllGridColumns)
                    }
                    SettingsNavigationRow(
                        Icons.Rounded.Translate,
                        "内容语言",
                        appLanguageTextMap[ui.appLanguage].orEmpty()
                    ) {
                        openSetting(SettingType.AppLanguage)
                    }
                }
            }
            item {
                LocalSettingsSection(title = "内容过滤") {
                    SettingsNavigationRow(Icons.Rounded.VisibilityOff, "评论过滤", "命中任意关键词即隐藏") {
                        mainNavController.navigate("commentFilter")
                    }
                }
            }
            item {
                LocalSettingsSection(title = "\u9690\u79c1") {
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Lock,
                        title = "\u5e94\u7528\u9501",
                        value = appLockStatusText
                    ) {
                        mainNavController.navigate("appLockSetting")
                    }
                    LocalSettingsSwitchRow(
                        icon = Icons.Rounded.ContentPaste,
                        title = "\u526a\u5207\u677f\u81ea\u52a8\u68c0\u6d4b",
                        value = ui.clipboardAutoDetectEnabled,
                        onCheckedChange = settingsViewModel::setClipboardAutoDetectEnabled
                    )
                    SettingsNavigationRow(
                        Icons.Rounded.Download,
                        "\u7f13\u5b58\u8def\u5f84",
                        if (cachePath.active) "\u6b63\u5728\u8fc1\u79fb · ${cachePath.progress}%"
                        else if (cachePath.treeUri.isBlank()) "\u9ed8\u8ba4\u8def\u5f84" else "\u81ea\u5b9a\u4e49\u8def\u5f84"
                    ) {
                        showCachePathDialog = true
                    }
                }
            }
            item {
                LocalSettingsSection(title = "\u8fde\u63a5") {
                    LocalSettingsSwitchRow(
                        icon = Icons.Rounded.CloudOff,
                        title = "本地收藏模式",
                        value = isLocalMode,
                        enabled = !isSyncingLocalFavorites,
                        valueText = if (isSyncingLocalFavorites) {
                            localModeExitStage ?: "正在准备同步"
                        } else "收藏更改暂存在本机，退出模式时尝试同步",
                        valueMaxLines = 2,
                        onCheckedChange = { enabled ->
                            if (isSyncingLocalFavorites) return@LocalSettingsSwitchRow
                            if (!enabled) {
                                showExitLocalModeConfirm = true
                            } else {
                                showLocalModeHelp = true
                            }
                        }
                    )
                    SettingsNavigationRow(
                        Icons.Rounded.Api,
                        "API 线路",
                        ui.apiEndpoint
                    ) {
                        openSetting(SettingType.Api)
                    }
                    SettingsNavigationRow(
                        Icons.Rounded.Dns,
                        "DoH 加密 DNS",
                        ui.dohSummaryText,
                    ) {
                        mainNavController.navigate("dohSetting")
                    }
                    SettingsNavigationRow(
                        Icons.Rounded.CloudSync,
                        "\u5f3a\u5236\u5237\u65b0\u6536\u85cf\u5939",
                        if (favoriteSyncState.isSyncing && favoriteSyncState.isForceRefresh) {
                            "\u6b63\u5728\u91cd\u5efa${favoriteSyncState.phase.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""} " +
                                "${favoriteSyncState.completed}/${favoriteSyncState.total}"
                        } else {
                            "\u91cd\u65b0\u83b7\u53d6\u6536\u85cf\u53ca\u5b8c\u6574\u5143\u6570\u636e"
                        }
                    ) {
                        if (!favoriteSyncState.isSyncing && !isSyncingLocalFavorites) {
                            showForceRefreshConfirm = true
                        }
                    }
                }
            }
            item {
                LocalSettingsSection(title = "\u9605\u8bfb") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("漫画图源", style = MaterialTheme.typography.bodyLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            imageSource.sources.forEach { source ->
                                FilterChip(
                                    selected = source.id == imageSource.selected,
                                    enabled = !imageSource.switching,
                                    onClick = { imageSources.select(source.id) },
                                    label = { Text(source.title) },
                                )
                            }
                        }
                        if (imageSource.switching) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    SettingsNavigationRow(Icons.Rounded.Tune, "\u56fe\u7247\u9884\u52a0\u8f7d", prefetchText(ui.prefetchCount)) {
                        openSetting(SettingType.PrefetchCount)
                    }
                    SettingsNavigationRow(Icons.AutoMirrored.Rounded.MenuBook, "\u9605\u8bfb\u6a21\u5f0f", readModeText(ui.readMode)) {
                        openSetting(SettingType.ReadMode)
                    }
                }
            }
            item {
                LocalSettingsSection(title = "\u901a\u77e5") {
                    SettingsNavigationRow(Icons.Rounded.Notifications, "\u901a\u77e5\u7ba1\u7406", ui.notificationSummaryText()) {
                        openSetting(SettingType.NotificationManagement)
                    }
                }
            }
            item {
                LocalSettingsSection(title = "\u5176\u4ed6") {
                    SettingsNavigationRow(Icons.Rounded.BugReport, "\u67e5\u770b\u65e5\u5fd7", "\u8c03\u8bd5\u548c\u9519\u8bef\u4fe1\u606f") {
                        mainNavController.navigate("logViewer")
                    }
                    SettingsNavigationRow(Icons.Rounded.CleaningServices, "缓存控制", "总额度、分项配额与下载豁免") {
                        mainNavController.navigate("cacheCleanup")
                    }
                    // Deprecated：备份控制入口已隐藏，旧备份页面及兼容代码暂时保留。
                    SettingsNavigationRow(Icons.Rounded.SystemUpdate, "\u68c0\u67e5\u66f4\u65b0", "\u67e5\u770b GitHub Release \u6700\u65b0\u7248\u672c") {
                        mainNavController.navigate("checkUpdate")
                    }
                }
            }
        }
    }
}
private fun prefetchText(value: Int): String {
    return when (value) {
        0 -> "\u5173\u95ed"
        1 -> "\u4e00\u5f20"
        2 -> "\u4e24\u5f20"
        3 -> "\u4e09\u5f20"
        else -> "$value \u5f20"
    }
}
private fun readModeText(value: String): String {
    return when (value) {
        "scroll" -> "\u6eda\u52a8"
        "page" -> "\u7ffb\u9875"
        "tap" -> "\u70b9\u51fb"
        else -> "\u6eda\u52a8"
    }
}

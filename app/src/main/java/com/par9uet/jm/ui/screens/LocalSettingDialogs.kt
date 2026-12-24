package com.par9uet.jm.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.par9uet.jm.data.models.AVAILABLE_APIS
import com.par9uet.jm.data.models.AVAILABLE_APP_LANGUAGES
import com.par9uet.jm.data.models.LauncherDisguise
import com.par9uet.jm.ui.viewModel.SettingsUiState
import com.par9uet.jm.ui.components.DiscreteSettingSlider
import com.par9uet.jm.ui.components.SelectDialog
import com.par9uet.jm.ui.components.SelectOption
import com.par9uet.jm.ui.glass.GlassModal

internal sealed class SettingType {
    object Api : SettingType()
    object LauncherDisguise : SettingType()
    object PrefetchCount : SettingType()
    object ReadMode : SettingType()
    object NotificationManagement : SettingType()
    object AllGridColumns : SettingType()
    object AppLanguage : SettingType()
}
private const val NOTIFICATION_ON_WITH_NAME = "on_with_name"
private const val NOTIFICATION_ON_WITHOUT_NAME = "on_without_name"
private const val NOTIFICATION_OFF = "off"
@Composable
internal fun SettingSelectDialogContent(
    visible: Boolean,
    settingType: SettingType,
    ui: SettingsUiState,
    settingsViewModel: com.par9uet.jm.ui.viewModel.SettingsViewModel,
    onDismiss: () -> Unit
) {
    // 网格列数使用滑块设置，不走选项列表
    if (settingType is SettingType.AllGridColumns) {
        AllGridColumnSliderDialog(
            visible = visible,
            homeColumns = ui.gridColumns.home,
            collectColumns = ui.gridColumns.collect,
            downloadColumns = ui.gridColumns.download,
            historyColumns = ui.gridColumns.history,
            searchColumns = ui.gridColumns.search,
            onConfirm = { home, collect, download, history, search ->
                settingsViewModel.applyGridColumns(home, collect, download, history, search)
                onDismiss()
            },
            onDismiss = onDismiss
        )
        return
    }
    val apiSelectOptionList by remember(AVAILABLE_APIS) {
        derivedStateOf { AVAILABLE_APIS.map { SelectOption(it.removePrefix("https://"), it) } }
    }
    val launcherDisguiseOptionList by remember {
        derivedStateOf { LauncherDisguise.entries.map { SelectOption(it.label, it.id) } }
    }
    val prefetchCountOptionList by remember {
        derivedStateOf {
            listOf(
                SelectOption("\u5173\u95ed", "0"),
                SelectOption("\u4e00\u5f20", "1"),
                SelectOption("\u4e24\u5f20", "2"),
                SelectOption("\u4e09\u5f20", "3"),
                SelectOption("\u56db\u5f20", "4"),
                SelectOption("\u4e94\u5f20", "5"),
                SelectOption("\u516d\u5f20", "6")
            )
        }
    }
    val appLanguageOptionList by remember {
        derivedStateOf {
            AVAILABLE_APP_LANGUAGES.map { SelectOption(appLanguageTextMap[it].orEmpty(), it) }
        }
    }
    val readModeOptionList by remember {
        derivedStateOf {
            listOf(
                SelectOption("\u6eda\u52a8", "scroll"),
                SelectOption("\u7ffb\u9875", "page"),
                SelectOption("\u70b9\u51fb", "tap")
            )
        }
    }
    val notificationOptionList by remember {
        derivedStateOf {
            listOf(
                SelectOption("\u5f00\u542f\u5e76\u663e\u793a\u6f2b\u753b\u540d", NOTIFICATION_ON_WITH_NAME),
                SelectOption("\u5f00\u542f\u4f46\u4e0d\u663e\u793a\u6f2b\u753b\u540d", NOTIFICATION_ON_WITHOUT_NAME),
                SelectOption("\u5173\u95ed", NOTIFICATION_OFF)
            )
        }
    }
    SelectDialog(
        visible = visible,
        title = settingTitle(settingType),
        value = settingValue(settingType, ui),
        modifier = Modifier.settingsDialogWidth(),
        selectOptionList = when (settingType) {
            is SettingType.Api -> apiSelectOptionList
            is SettingType.LauncherDisguise -> launcherDisguiseOptionList
            is SettingType.PrefetchCount -> prefetchCountOptionList
            is SettingType.ReadMode -> readModeOptionList
            is SettingType.NotificationManagement -> notificationOptionList
            is SettingType.AppLanguage -> appLanguageOptionList
        },
        onSelect = {
            when (settingType) {
                is SettingType.Api -> settingsViewModel.selectApi(it)
                is SettingType.LauncherDisguise -> settingsViewModel.selectLauncherDisguise(it)
                is SettingType.PrefetchCount -> settingsViewModel.setPrefetchCount(it.toIntOrNull() ?: 0)
                is SettingType.ReadMode -> settingsViewModel.setReadMode(it)
                is SettingType.NotificationManagement -> {
                    settingsViewModel.applyNotificationSetting(
                        show = it != NOTIFICATION_OFF,
                        showName = it == NOTIFICATION_ON_WITH_NAME
                    )
                }
                is SettingType.AppLanguage -> settingsViewModel.selectAppLanguage(it)
            }
            onDismiss()
        },
        onDismissRequest = onDismiss
    )
}
@Composable
internal fun AllGridColumnSliderDialog(
    visible: Boolean,
    homeColumns: Int,
    collectColumns: Int,
    downloadColumns: Int,
    historyColumns: Int,
    searchColumns: Int,
    onConfirm: (Int, Int, Int, Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val columnValues = (0..6).toList()
    fun columnValue(value: Int) = value.coerceIn(0, 6).toFloat()
    var home by remember { mutableFloatStateOf(columnValue(homeColumns)) }
    var collect by remember { mutableFloatStateOf(columnValue(collectColumns)) }
    var download by remember { mutableFloatStateOf(columnValue(downloadColumns)) }
    var history by remember { mutableFloatStateOf(columnValue(historyColumns)) }
    var search by remember { mutableFloatStateOf(columnValue(searchColumns)) }

    LaunchedEffect(visible) {
        if (visible) {
            home = columnValue(homeColumns)
            collect = columnValue(collectColumns)
            download = columnValue(downloadColumns)
            history = columnValue(historyColumns)
            search = columnValue(searchColumns)
        }
    }

    @Composable
    fun SliderRow(
        icon: ImageVector,
        label: String,
        value: Float,
        onChange: (Float) -> Unit,
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    text = if (value <= 0f) "自适应" else "${value.toInt()} 列",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            DiscreteSettingSlider(
                labels = listOf("自适应", "1", "2", "3", "4", "5", "6"),
                selectedIndex = columnValues.indexOf(value.toInt()).coerceAtLeast(0),
                onSelected = { onChange(columnValues[it].toFloat()) },
                description = "${label}网格列数",
            )
        }
    }

    val density = LocalDensity.current
    val screenHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    // Native backdrops sit below the sharp toolbar overlay. Keep the modal clear of that chrome.
    val topChrome = with(density) { WindowInsets.statusBars.getTop(this).toDp() } +
        com.par9uet.jm.ui.glass.AppGlassTopBarDefaults.ContentHeight + 16.dp
    val maxHeight = minOf(screenHeight * 0.85f, (screenHeight - topChrome * 2).coerceAtLeast(1.dp))
    GlassModal(
        visible = visible,
        onDismissRequest = onDismiss,
        surfaceId = "settings-grid-columns-glass-modal",
        modifier = Modifier.settingsDialogWidth().testTag("grid-columns-dialog"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("网格列数", style = MaterialTheme.typography.titleLarge)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "拖动滑块设置各页面每行显示的漫画数量，0 = 自适应\n如果启用了较高的列数可能导致设备卡顿。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SliderRow(Icons.Rounded.Home, "首页", home) { home = it }
                SliderRow(Icons.Rounded.Bookmarks, "收藏夹", collect) { collect = it }
                SliderRow(Icons.Rounded.Download, "下载中心", download) { download = it }
                SliderRow(Icons.Rounded.History, "历史记录", history) { history = it }
                SliderRow(Icons.Rounded.Search, "搜索", search) { search = it }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(onClick = {
                    onConfirm(home.toInt(), collect.toInt(), download.toInt(), history.toInt(), search.toInt())
                }) { Text("确定") }
            }
        }
    }
}
private fun settingTitle(type: SettingType): String {
    return when (type) {
        is SettingType.Api -> "API 线路"
        is SettingType.LauncherDisguise -> "\u56fe\u6807\u4f2a\u88c5"
        is SettingType.PrefetchCount -> "\u56fe\u7247\u9884\u52a0\u8f7d"
        is SettingType.ReadMode -> "\u9605\u8bfb\u6a21\u5f0f"
        is SettingType.NotificationManagement -> "\u901a\u77e5\u7ba1\u7406"
        is SettingType.AllGridColumns -> "\u7f51\u683c\u5217\u6570"
        is SettingType.AppLanguage -> "\u5185\u5bb9\u8bed\u8a00"
    }
}
private fun settingValue(type: SettingType, ui: SettingsUiState): String {
    return when (type) {
        is SettingType.Api -> ui.apiEndpoint
        is SettingType.LauncherDisguise -> LauncherDisguise.fromId(ui.launcherDisguiseId).id
        is SettingType.PrefetchCount -> "${ui.prefetchCount}"
        is SettingType.ReadMode -> ui.readMode
        is SettingType.NotificationManagement -> when {
            !ui.notification.show -> NOTIFICATION_OFF
            ui.notification.showName -> NOTIFICATION_ON_WITH_NAME
            else -> NOTIFICATION_ON_WITHOUT_NAME
        }
        is SettingType.AllGridColumns -> ""
        is SettingType.AppLanguage -> ui.appLanguage
    }
}

@Composable
internal fun ImageSourceDialog(
    viewModel: com.par9uet.jm.ui.viewModel.ImageSourceViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    SelectDialog(
        visible = true,
        title = "漫画图源",
        value = state.selected.toString(),
        modifier = Modifier.settingsDialogWidth(),
        selectOptionList = state.sources.map { SelectOption(it.title, it.id.toString()) },
        onSelect = {
            viewModel.select(it.toInt())
            onDismiss()
        },
        onDismissRequest = onDismiss,
    )
}

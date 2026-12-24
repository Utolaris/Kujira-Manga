package com.par9uet.jm.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.par9uet.jm.ui.components.CommonScaffold
import com.par9uet.jm.ui.components.MotionButton
import com.par9uet.jm.ui.components.MotionTextButton
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.viewModel.OfficialTagsState
import com.par9uet.jm.ui.viewModel.OfficialTagsViewModel
import com.par9uet.jm.ui.viewModel.TagSync
import org.koin.compose.viewmodel.koinViewModel

private enum class TagDialog { SAVE, DISCARD }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OfficialTagsScreen(viewModel: OfficialTagsViewModel = koinViewModel()) {
    val nav = LocalMainNavController.current
    val state by viewModel.state.collectAsState()
    val form = state.form
    var query by remember { mutableStateOf("") }
    var selectedOnly by remember { mutableStateOf(false) }
    var dialog by remember(state) { mutableStateOf<TagDialog?>(null) }
    val back: () -> Unit = {
        if (state.changed && state.editable) dialog = TagDialog.DISCARD else nav.popBackStack()
    }
    BackHandler(enabled = state.changed && state.editable, onBack = back)
    CommonScaffold(
        title = "官方标签屏蔽",
        onNavigateBack = back,
        actions = {
            if (form != null && !state.changed && state.sync != TagSync.LOADING) {
                MotionTextButton(onClick = viewModel::refresh) { Text("刷新") }
            }
        },
        bottomBar = {
            if (form != null && form.editable) {
                Surface(shadowElevation = 2.dp) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MotionTextButton(
                            onClick = { viewModel.edit(form.saved) },
                            enabled = state.editable && state.changed,
                        ) { Text("撤销修改") }
                        MotionButton(
                            onClick = { dialog = TagDialog.SAVE },
                            modifier = Modifier.weight(1f),
                            enabled = state.editable && state.changed,
                        ) { Text("同步到账号（${state.selected.size}）") }
                    }
                }
            }
        },
        overlayContent = {
            if (dialog == TagDialog.SAVE && form != null) {
                GlassConfirmDialog(
                    visible = true,
                    title = if (state.selected.isEmpty()) "清空官方屏蔽列表？" else "同步到官方账号？",
                    message = buildString {
                        val added = state.selected - form.saved
                        val removed = form.saved - state.selected
                        if (added.isNotEmpty()) appendLine("新增屏蔽：" + added.joinToString("、"))
                        if (removed.isNotEmpty()) appendLine("取消屏蔽：" + removed.joinToString("、"))
                        append(if (form.nextPreview.isBlank()) "确认后可能暂时无法再次修改。" else "预计下次可修改：${form.nextPreview}")
                    },
                    confirmText = "确认同步",
                    onConfirm = { dialog = null; viewModel.save() },
                    onDismiss = { dialog = null },
                    destructive = state.selected.isEmpty(),
                )
            }
            if (dialog == TagDialog.DISCARD) {
                GlassConfirmDialog(
                    visible = true, title = "放弃修改？", message = "这些修改还没有同步到官方账号。",
                    confirmText = "放弃", dismissText = "继续编辑", destructive = true,
                    onConfirm = { dialog = null; nav.popBackStack() }, onDismiss = { dialog = null },
                )
            }
        },
    ) { top, bottom ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, top + 12.dp, 16.dp, bottom + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                TagSyncStatus(state, viewModel::refresh) { nav.navigate("login?reauthenticate=true") }
            }
            if (form != null) {
                item {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text("搜索官方标签") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = selectedOnly, onClick = { selectedOnly = !selectedOnly },
                            label = { Text("只看已选 · ${state.selected.size}") },
                        )
                        if (state.editable && state.selected.isNotEmpty()) {
                            MotionTextButton(onClick = { viewModel.edit(emptySet()); selectedOnly = false }) {
                                Text("清空全部")
                            }
                        }
                    }
                    val tags = state.options.filter {
                        (!selectedOnly || it in state.selected) && it.contains(query.trim(), ignoreCase = true)
                    }
                    if (tags.isEmpty()) Text(if (selectedOnly && state.selected.isEmpty()) "尚未选择标签" else "没有匹配的标签")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tags.forEach { tag ->
                            val selected = tag in state.selected
                            FilterChip(
                                selected = selected, enabled = state.editable,
                                onClick = { viewModel.toggle(tag) }, label = { Text(tag) },
                                leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null) }) else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagSyncStatus(state: OfficialTagsState, refresh: () -> Unit, login: () -> Unit) {
    val form = state.form
    val text = when (state.sync) {
        TagSync.LOGIN -> "请先登录官方账号"
        TagSync.LOCAL -> "退出本地收藏模式后可同步官方标签"
        TagSync.LOADING -> "正在读取官方标签…"
        TagSync.FAILED -> "读取失败，请检查网络或 API 线路"
        TagSync.SYNCED -> "已同步 · 屏蔽 ${state.selected.size} 个标签"
        TagSync.EDITING -> "有未同步的修改"
        TagSync.SAVING -> "正在提交修改…"
        TagSync.VERIFYING -> "正在核对官方屏蔽列表…"
        TagSync.UNKNOWN -> "同步结果待确认，请重新核对"
        TagSync.DIFFERENT -> if (state.changed) "同步未生效，已保留你的修改" else "同步未生效，已显示官方列表"
    }
    val error = state.sync in setOf(TagSync.FAILED, TagSync.UNKNOWN, TagSync.DIFFERENT)
    Surface(
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text, style = MaterialTheme.typography.titleMedium)
            if (state.sync in setOf(TagSync.LOADING, TagSync.SAVING, TagSync.VERIFYING)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (form != null) {
                if (form.lastConfirmed.isNotBlank()) Text("上次确认：${form.lastConfirmed}")
                if (!form.editable) {
                    Text(when {
                        form.level < 8 -> "当前等级 ${form.level}，达到 8 级后开放编辑。"
                        form.lockReason.isNotBlank() -> form.lockReason
                        else -> "官方暂未开放编辑。"
                    })
                    if (form.nextEditable.isNotBlank()) Text("下次可修改：${form.nextEditable}")
                }
            }
            when (state.sync) {
                TagSync.LOGIN -> MotionTextButton(onClick = login) { Text("去登录") }
                TagSync.FAILED -> MotionTextButton(onClick = refresh) { Text("重新读取") }
                TagSync.UNKNOWN -> MotionTextButton(onClick = refresh) { Text("重新核对") }
                else -> Unit
            }
        }
    }
}

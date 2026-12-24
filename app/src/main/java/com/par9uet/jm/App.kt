package com.par9uet.jm

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import coil.ImageLoader
import com.par9uet.jm.coil.CoverImageHostResolver
import com.par9uet.jm.coil.CoverImageLoaderHolder
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.session.LocalModeCoordinator
import com.par9uet.jm.session.NightLocalModePrompt
import com.par9uet.jm.startup.PostStartupCoordinator
import com.par9uet.jm.ui.components.AppSnackbarHost
import com.par9uet.jm.ui.components.CoverPipelineEnvironment
import com.par9uet.jm.ui.components.JmCoverImage
import com.par9uet.jm.ui.components.LocalCoverPipelineEnvironment
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import com.par9uet.jm.ui.components.currentCoverImageLoader
import com.par9uet.jm.ui.glass.GlassCaptureHost
import com.par9uet.jm.ui.glass.GlassModal
import com.par9uet.jm.ui.models.ComicDetailOpener
import com.par9uet.jm.ui.models.LocalComicDetailLoader
import com.par9uet.jm.ui.models.LocalComicDetailOpener
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import com.par9uet.jm.ui.models.LocalTabletLayoutPromptPending
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.navigation.RetainedMainNavigation
import com.par9uet.jm.ui.screens.AppLockScreen
import com.par9uet.jm.ui.screens.AppScreen
import com.par9uet.jm.ui.screens.GlassConfirmDialog
import com.par9uet.jm.ui.screens.NsfwWarningDialog
import com.par9uet.jm.ui.screens.ProvideTabletLayout
import com.par9uet.jm.ui.screens.SettingsUnavailableScreen
import com.par9uet.jm.ui.screens.TabletLayoutPromptDialog
import com.par9uet.jm.ui.screens.WelcomeScreen
import com.par9uet.jm.ui.viewModel.AppDestination
import com.par9uet.jm.ui.viewModel.AppEntryCoordinator
import com.par9uet.jm.ui.viewModel.ComicDetailViewModel
import com.par9uet.jm.ui.viewModel.MainContentCoordinator
import com.par9uet.jm.update.AutoUpdateChecker
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun App(
    toastManager: ToastManager = getKoin().get(),
    postStartupCoordinator: PostStartupCoordinator = getKoin().get(),
) {
    val koin = getKoin()
    val entry = remember(koin) { koin.get<AppEntryCoordinator>() }
    val state by entry.state.collectAsState(initial = remember(entry) { entry.currentState() })
    val misc by entry.misc.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalContext.current.findActivity()

    // 首帧交还给用户后再启动后台任务，优先于绘制完成回调和权限请求。
    LaunchedEffect(postStartupCoordinator) {
        withFrameNanos { }
        postStartupCoordinator.start()
    }

    DisposableEffect(lifecycleOwner, activity, entry) {
        fun leaveForeground() {
            entry.leaveForeground()
            // 窗口可能在重组前被冻结，先同步保护最近任务的快照。
            activity?.setScreenSecure(entry.currentState().secureWindow)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) leaveForeground()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        activity?.setOnWindowFocusLostListener {
            // 系统对话框导致失焦时 Activity 可能仍处于 RESUMED。
            if (activity.lifecycle.currentState != Lifecycle.State.RESUMED) leaveForeground()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            activity?.setOnWindowFocusLostListener(null)
        }
    }
    DisposableEffect(activity, state.secureWindow) {
        activity?.setScreenSecure(state.secureWindow)
        onDispose { }
    }
    LaunchedEffect(state.showMain, activity) {
        withFrameNanos { }
        activity?.reportFullyDrawn()
        if (state.showMain && activity != null) {
            activity.requestNotificationPermissionIfNeeded()
            entry.onMainVisible()
        }
    }

    ProvideTabletLayout(
        tabletLayoutEnabled = misc.tabletLayoutEnabled,
        onSeedTabletLayout = { entry.seedTabletLayout(it) },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            RetainedMainNavigation(visible = state.showMain) { mainNavController ->
                val content = remember(koin) { koin.get<MainContentCoordinator>() }
                val remoteImageHost by entry.remoteImageHost.collectAsState()
                val comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel()
                val detailOpener = remember(mainNavController, comicDetailViewModel) {
                    ComicDetailOpener { comic ->
                        comicDetailViewModel.prepareDetail(comic)
                        mainNavController.navigate("comicDetail/${comic.id}")
                    }
                }
                CompositionLocalProvider(
                    LocalRemoteImageHost provides remoteImageHost,
                    LocalComicDetailLoader provides content,
                    LocalComicDetailOpener provides detailOpener,
                    LocalCoverPipelineEnvironment provides coverEnvironment(),
                ) {
                    MainAppContent(
                        mainNavController = mainNavController,
                        clipboardAutoDetectEnabled = misc.clipboardAutoDetectEnabled,
                        entry = entry,
                        content = content,
                        toastManager = toastManager,
                        showNsfwDialog = state.showWarning,
                    )
                }
            }
            when (val destination = state.destination) {
                AppDestination.UNAVAILABLE -> SettingsUnavailableScreen(onRetry = entry::retrySettings)
                AppDestination.WELCOME -> WelcomeScreen()
                AppDestination.PASSWORD, AppDestination.PATTERN -> AppLockScreen(
                    pattern = destination == AppDestination.PATTERN,
                    passwordLength = state.passwordLength,
                    onSubmit = { entry.submit(destination, it) },
                )
                AppDestination.MAIN -> Unit
            }
        }
    }
}

@Composable
private fun coverEnvironment(): CoverPipelineEnvironment {
    val koin = getKoin()
    val coverLoaderHolder = remember(koin) { koin.get<CoverImageLoaderHolder>() }
    val coverHostResolver = remember(koin) { koin.get<CoverImageHostResolver>() }
    val activeCoverLoader by coverLoaderHolder.loader.collectAsState()
    val coverNetworkGeneration by coverHostResolver.networkGeneration.collectAsState()
    return remember(
        activeCoverLoader,
        coverHostResolver,
        coverNetworkGeneration,
        coverLoaderHolder.foregroundWork,
    ) {
        CoverPipelineEnvironment(
            imageLoader = activeCoverLoader,
            resolver = coverHostResolver,
            networkGeneration = coverNetworkGeneration,
            foregroundWork = coverLoaderHolder.foregroundWork,
        )
    }
}

@Composable
private fun MainAppContent(
    mainNavController: NavHostController,
    clipboardAutoDetectEnabled: Boolean,
    entry: AppEntryCoordinator,
    content: MainContentCoordinator,
    toastManager: ToastManager,
    showNsfwDialog: Boolean,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboard.current
    val koin = getKoin()
    val remoteHost = LocalRemoteImageHost.current
    val clipboardPreview by content.preview.collectAsState()

    LaunchedEffect(mainNavController, content) {
        withFrameNanos { }
        // 先让导航宿主恢复原有返回栈，再由协调器决定是否续读。
        withTimeoutOrNull(300L) { mainNavController.currentBackStackEntryFlow.first() }
        content.restoreReading(
            currentRoute = { mainNavController.currentDestination?.route },
            navigate = { mainNavController.navigate(it) },
        )
    }

    LaunchedEffect(lifecycleOwner, clipboardAutoDetectEnabled, clipboard, content) {
        if (clipboardAutoDetectEnabled) {
            content.observeClipboard(
                lifecycleOwner.lifecycle.currentStateFlow
                    .filter { it == Lifecycle.State.RESUMED }
                    .map { clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.toString().orEmpty() },
            )
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        toastManager.message.collect { text ->
            // Central transient-feedback policy: every message is visible for ~5 seconds.
            // Indefinite duration keeps the current snackbar on screen until the timeout
            // cancels it, so queued messages display in order without overwriting.
            withTimeoutOrNull(5_000L) {
                snackbarHostState.showSnackbar(
                    message = text,
                    actionLabel = null,
                    duration = SnackbarDuration.Indefinite,
                )
            }
        }
    }

    val nightLocalModePrompt: NightLocalModePrompt = koin.get()
    val localModeCoordinator: LocalModeCoordinator = koin.get()
    LaunchedEffect(localModeCoordinator, lifecycleOwner) {
        localModeCoordinator.monitorAutomaticExit(
            lifecycleOwner.lifecycle.currentStateFlow.map { it == Lifecycle.State.RESUMED },
        )
    }
    var nightLocalModePromptAccountId by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(nightLocalModePrompt, localModeCoordinator) {
        localModeCoordinator.currentPrompts(nightLocalModePrompt).collect { nightLocalModePromptAccountId = it }
    }
    val autoUpdateChecker: AutoUpdateChecker = koin.get()
    val pendingRelease = autoUpdateChecker.prompt.collectAsState().value
    // 新装平板：等 NSFW 提示处理完后再问，避免两层弹窗叠在一起。
    val tabletPromptPending = LocalTabletLayoutPromptPending.current

    // App 级弹窗必须落在 GlassCaptureHost 的 overlay 内：GlassSurface 只有在 registry
    // 作用域里才会注册成 native 玻璃背板，放在宿主外面会静默退化成纯色面板。
    // source 是当前页面，弹窗才能采样到真实内容做高斯模糊。
    // GlassCaptureHost 从 LocalMainNavController 取导航并转发进独立 overlay 组合，
    // 这里必须先提供（AppScreen 内部的提供对宿主不可见）。
    CompositionLocalProvider(LocalMainNavController provides mainNavController) {
        GlassCaptureHost(
            modifier = Modifier.fillMaxSize(),
            sourceContent = {
                Box(modifier = Modifier.fillMaxSize()) {
                    AppScreen(externalNavController = mainNavController, listPositionMemory = koin.get())
                    AppSnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 80.dp)
                            .imePadding()
                    )
                }
            },
            overlayContent = {
                Box(modifier = Modifier.fillMaxSize()) {
                    GlassConfirmDialog(
                        visible = nightLocalModePromptAccountId != null,
                        title = "登录态频繁失效",
                        message = "夜间风控可能导致登录被踢。可切换到本地收藏模式，继续使用收藏与历史（仅存本地）。",
                        confirmText = "进入本地收藏模式",
                        dismissText = "暂不",
                        onConfirm = {
                            val accountId = nightLocalModePromptAccountId
                            nightLocalModePromptAccountId = null
                            if (accountId != null) localModeCoordinator.enterLocalMode(accountId)
                        },
                        onDismiss = { nightLocalModePromptAccountId = null },
                        surfaceId = "night-local-mode-prompt",
                    )
                    if (showNsfwDialog) {
                        NsfwWarningDialog(
                            visible = showNsfwDialog,
                            onAccept = entry::dismissWarning,
                            onDismiss = { entry.dismissWarning(false) },
                        )
                    }

                    if (tabletPromptPending && !showNsfwDialog) {
                        TabletLayoutPromptDialog(
                            visible = true,
                            onEnable = { entry.setTabletLayout(true) },
                            onDisable = { entry.setTabletLayout(false) },
                        )
                    }

                    if (pendingRelease != null && !showNsfwDialog && !tabletPromptPending) {
                        GlassConfirmDialog(
                            visible = true,
                            title = "发现新版本",
                            message = "当前 ${BuildConfig.VERSION_NAME}，最新为 ${pendingRelease.version}。是否前往下载更新？",
                            confirmText = "更新",
                            dismissText = "取消",
                            onConfirm = {
                                autoUpdateChecker.dismiss()
                                mainNavController.navigate("checkUpdate")
                            },
                            onDismiss = { autoUpdateChecker.dismiss() },
                            surfaceId = "auto-update-prompt",
                        )
                    }

                    clipboardPreview?.let { preview ->
                        ClipboardDetectedComicDialog(
                            visible = true,
                            comic = preview.comic,
                            remoteHost = remoteHost,
                            onDismiss = content::dismissPreview,
                            onNavigate = {
                                content.openPreview()?.let { mainNavController.navigate("comicDetail/$it") }
                            },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun ClipboardDetectedComicDialog(
    visible: Boolean,
    comic: Comic,
    onDismiss: () -> Unit,
    onNavigate: () -> Unit,
    remoteHost: String,
    imageLoader: ImageLoader = currentCoverImageLoader(),
) {
    GlassModal(
        visible = visible,
        onDismissRequest = onDismiss,
        surfaceId = "clipboard-comic-glass",
        modifier = Modifier.widthIn(max = 420.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("检测到漫画编码", fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                JmCoverImage(
                    comicId = comic.id,
                    remoteHost = remoteHost,
                    imageLoader = imageLoader,
                    contentDescription = "${comic.name}的封面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(96.dp)
                        .height(128.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "JM${comic.id}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = comic.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (comic.authorList.isNotEmpty()) {
                        Text(
                            text = "作者：${comic.authorList.joinToString("、")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (comic.tagList.isNotEmpty()) {
                        Text(
                            text = "标签：${comic.tagList.take(8).joinToString("、")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(onClick = onNavigate) { Text("跳转详情") }
            }
        }
    }
}

private tailrec fun Context.findActivity(): MainActivity? {
    return when (this) {
        is MainActivity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}

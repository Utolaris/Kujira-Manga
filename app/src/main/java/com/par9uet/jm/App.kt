package com.par9uet.jm

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.par9uet.jm.session.ClipboardDetectionSession
import android.content.Context
import android.view.WindowManager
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.flow.first
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.navigation.RetainedMainNavigation
import com.par9uet.jm.ui.models.ComicDetailLoader
import com.par9uet.jm.ui.models.ComicDetailOpener
import com.par9uet.jm.ui.models.LocalComicDetailLoader
import com.par9uet.jm.ui.models.LocalComicDetailOpener
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import com.par9uet.jm.ui.viewModel.ComicDetailViewModel
import coil.ImageLoader
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.startup.PostStartupCoordinator
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.ReaderResumeManager
import com.par9uet.jm.storage.RemoteConfigPreferences
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.ui.components.JmCoverImage
import com.par9uet.jm.ui.components.AppSnackbarHost
import com.par9uet.jm.ui.glass.GlassCaptureHost
import com.par9uet.jm.ui.glass.GlassModal
import com.par9uet.jm.ui.screens.AppLockScreen
import com.par9uet.jm.ui.screens.AppScreen
import com.par9uet.jm.ui.screens.NsfwWarningDialog
import com.par9uet.jm.ui.screens.ProvideTabletLayout
import com.par9uet.jm.ui.screens.SettingsUnavailableScreen
import com.par9uet.jm.ui.screens.TabletLayoutPromptDialog
import com.par9uet.jm.ui.screens.WelcomeScreen
import com.par9uet.jm.ui.models.LocalTabletLayoutPromptPending
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun App(
    toastManager: ToastManager = getKoin().get(),
    localSettingManager: LocalSettingManager = getKoin().get(),
    postStartupCoordinator: PostStartupCoordinator = getKoin().get(),
    remoteConfigPreferences: RemoteConfigPreferences = getKoin().get(),
    connectionModeStatus: com.par9uet.jm.core.model.ConnectionModeStatus = getKoin().get(),
) {
    val appLock by localSettingManager.appLock.collectAsState()
    val securityLoadBlocked by localSettingManager.securityLoadBlocked.collectAsState()
    val onboardingCompleted by localSettingManager.onboardingCompleted.collectAsState()
    val nsfwWarningDismissed by localSettingManager.nsfwWarningDismissed.collectAsState()
    val miscSettings by localSettingManager.misc.collectAsState()
    // Temporary Keystore/storage outages must not look like a fresh unlocked install.
    // An enabled app lock always outranks onboarding: restoring a file that reopens onboarding
    // must not become a path around the existing credential (see applyLocalSetting).
    val showOnboarding = !onboardingCompleted && !securityLoadBlocked && !appLock.enabled
    var isLocked by remember { mutableStateOf(appLock.enabled || securityLoadBlocked) }
    // 仅当用户在「本次离开前台之后」完成解锁才允许继续用；回前台且仍启用锁则强制上锁。
    // 解决「回桌面再立刻点回来」时不完整投递 ON_PAUSE、或重组晚于 ON_RESUME 导致的漏锁。
    val unlockedAfterLeave = remember { mutableStateOf(false) }
    var sessionNsfwDismissed by remember { mutableStateOf(nsfwWarningDismissed) }

    // 这里只读选首屏所需的小块本地状态。网络、历史、图标入口、通知渠道与账号工作都等首帧
    // 交还给用户之后，由 PostStartupCoordinator 启动，不和首帧的 CPU/磁盘工作抢资源。
    // 同一作用域内先声明先启动：下面这个 effect 先于绘制完成回调与权限请求运行。
    LaunchedEffect(Unit) {
        withFrameNanos { }
        postStartupCoordinator.start()
    }

    LaunchedEffect(appLock.enabled) {
        if (!appLock.enabled && !securityLoadBlocked) {
            isLocked = false
        } else if (appLock.enabled && !unlockedAfterLeave.value) {
            // 存储后到：启用锁后仍须停在锁屏，不能因首帧时 enabled 尚未就绪而放行。
            isLocked = true
        }
    }
    LaunchedEffect(securityLoadBlocked) {
        if (securityLoadBlocked) isLocked = true
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val appLockEnabled = appLock.enabled
    val lockActivity = LocalContext.current.findActivity()
    DisposableEffect(lifecycleOwner, appLockEnabled, lockActivity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    unlockedAfterLeave.value = false
                    if (appLockEnabled) isLocked = true
                }
                Lifecycle.Event.ON_RESUME, Lifecycle.Event.ON_START -> {
                    if (appLockEnabled && !unlockedAfterLeave.value) isLocked = true
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        lockActivity?.setOnWindowFocusLostListener {
            // 窗口失焦（回桌面/多任务）与 pause 互补；系统对话框导致的短暂失焦
            // 不在此处理：仅当已离开 RESUMED 或即将 pause 时由生命周期分支兜底。
            if (lockActivity.lifecycle.currentState == Lifecycle.State.RESUMED) {
                // 仍 RESUMED 且失焦：多半是系统对话框，不加锁。
                return@setOnWindowFocusLostListener
            }
            unlockedAfterLeave.value = false
            if (appLockEnabled) isLocked = true
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            lockActivity?.setOnWindowFocusLostListener(null)
        }
    }

    // FLAG_SECURE only while actually locked. ON_PAUSE already flips isLocked before the
    // window freezes, so recents cannot capture unlocked content; unlocked usage may screenshot.
    val secureWindowContext = LocalContext.current
    DisposableEffect(isLocked) {
        val window = secureWindowContext.findActivity()?.window
        if (window != null) {
            if (isLocked) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        onDispose { }
    }

    val showAppLock = !securityLoadBlocked && appLock.enabled && isLocked
    val showNsfwDialog = !securityLoadBlocked && !showAppLock && !showOnboarding &&
        !sessionNsfwDismissed && !nsfwWarningDismissed

    // 首帧后上报绘制完成并请求通知权限。它与上面的启动 effect 同一作用域、后声明，
    // 因此在启动链开跑之后才执行；引导页与锁屏页不提权。
    val context = LocalContext.current
    var localModeColdNoticeShown by remember { mutableStateOf(false) }
    LaunchedEffect(showOnboarding, showAppLock, securityLoadBlocked) {
        withFrameNanos { }
        context.findActivity()?.let { activity ->
            activity.reportFullyDrawn()
            if (!showOnboarding && !showAppLock && !securityLoadBlocked) {
                activity.requestNotificationPermissionIfNeeded()
                if (!localModeColdNoticeShown && connectionModeStatus.isLocalMode) {
                    localModeColdNoticeShown = true
                    toastManager.showAsync("当前处于本地收藏模式")
                }
            }
        }
    }

    // Main content first, lock/onboarding/security overlay after: lock must win z-order
    // if a frame ever composes both (recents restore, HyperOS resume animation).
    ProvideTabletLayout(
        tabletLayoutEnabled = miscSettings.tabletLayoutEnabled,
        onSeedTabletLayout = { detected -> localSettingManager.seedTabletLayoutEnabled(detected) },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
        // 远端图片主机是 App 级环境值：在这里读一次，组件与页面只消费环境值，
        // 避免每个看图的地方各自依赖 storage 端口。
        val remoteImageHost by remoteConfigPreferences.remoteImageHost.collectAsState()
        val koin = getKoin()
        val detailLoader = remember(koin) {
            ComicDetailLoader { id ->
                withContext(Dispatchers.IO) {
                    val outcome = runCatching { koin.get<ComicRepository>().getComicDetail(id) }
                    // runCatching 会连 CancellationException 一起吞掉，把它当成"详情获取失败"
                    // 会让协程取消无法传播（经典坑）。必须原样抛出。
                    outcome.exceptionOrNull()?.let { error ->
                        if (error is CancellationException) throw error
                    }
                    when (val result = outcome.getOrNull()) {
                        is NetWorkResult.Success -> result.data
                        else -> null
                    }
                }
            }
        }
        val coverLoaderHolder = remember(koin) { koin.get<com.par9uet.jm.coil.CoverImageLoaderHolder>() }
        val coverHostResolver = remember(koin) { koin.get<com.par9uet.jm.coil.CoverImageHostResolver>() }
        val activeCoverLoader by coverLoaderHolder.loader.collectAsState()
        val coverNetworkGeneration by coverHostResolver.networkGeneration.collectAsState()
        val coverPipelineEnv = remember(
            activeCoverLoader,
            coverHostResolver,
            coverNetworkGeneration,
            coverLoaderHolder.foregroundWork,
        ) {
            com.par9uet.jm.ui.components.CoverPipelineEnvironment(
                imageLoader = activeCoverLoader,
                resolver = coverHostResolver,
                networkGeneration = coverNetworkGeneration,
                foregroundWork = coverLoaderHolder.foregroundWork,
            )
        }
        CompositionLocalProvider(
            LocalRemoteImageHost provides remoteImageHost,
            LocalComicDetailLoader provides detailLoader,
            com.par9uet.jm.ui.components.LocalCoverPipelineEnvironment provides coverPipelineEnv,
        ) {
            RetainedMainNavigation(visible = !showOnboarding && !showAppLock && !securityLoadBlocked) { mainNavController ->
                // 在根上准备"打开详情"的编排：先用列表项预置详情状态，再导航。
                // ui/components 只读 CompositionLocal，不依赖 ViewModel。
                val comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel()
                val detailOpener = remember(mainNavController, comicDetailViewModel) {
                    ComicDetailOpener { comic ->
                        comicDetailViewModel.prepareDetail(comic)
                        mainNavController.navigate("comicDetail/${comic.id}")
                    }
                }
                CompositionLocalProvider(LocalComicDetailOpener provides detailOpener) {
                    MainAppContent(
                        mainNavController = mainNavController,
                        clipboardAutoDetectEnabled = miscSettings.clipboardAutoDetectEnabled,
                        localSettingManager = localSettingManager,
                        toastManager = toastManager,
                        showNsfwDialog = showNsfwDialog,
                        onNsfwDismissed = { sessionNsfwDismissed = true },
                    )
                }
            }
        }
        when {
            securityLoadBlocked -> SettingsUnavailableScreen(
                onRetry = { localSettingManager.reloadSettings() }
            )

            showOnboarding -> WelcomeScreen(
                onComplete = {
                    val enabled = localSettingManager.appLock.value.enabled
                    isLocked = enabled
                    unlockedAfterLeave.value = !enabled
                }
            )

            showAppLock -> AppLockScreen(
                unlockMode = appLock.unlockMode,
                correctPassword = appLock.password,
                correctPattern = appLock.pattern,
                passwordLength = appLock.passwordLength,
                onUnlock = {
                    isLocked = false
                    unlockedAfterLeave.value = true
                }
            )
        }
        }
    }
}

@Composable
private fun MainAppContent(
    mainNavController: NavHostController,
    clipboardAutoDetectEnabled: Boolean,
    localSettingManager: LocalSettingManager,
    toastManager: ToastManager,
    showNsfwDialog: Boolean,
    onNsfwDismissed: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val koin = getKoin()
    val clipboardSession = remember(koin) { koin.get<ClipboardDetectionSession>() }
    var lastClipboardText by remember { mutableStateOf("") }
    var clipboardDetectedComicId by remember { mutableStateOf<Int?>(null) }
    var clipboardPreview by remember { mutableStateOf<Pair<Int, Comic>?>(null) }
    var pendingNavComicId by remember { mutableIntStateOf(-1) }

    // Process death while reading never runs onDispose. If Navigation could not restore the
    // back stack (HyperOS cold start), fall back to the durable reader resume mark.
    LaunchedEffect(Unit) {
        withFrameNanos { }
        // 等待导航宿主挂上初始目的地即触发，避免固定 300ms 延迟拖慢冷启动续读。
        kotlinx.coroutines.withTimeoutOrNull(300L) {
            mainNavController.currentBackStackEntryFlow.first()
        }
        val route = mainNavController.currentDestination?.route
        if (route != null && !route.startsWith("tab")) return@LaunchedEffect
        val session = koin.get<ReaderResumeManager>().peekResumable() ?: return@LaunchedEffect
        val target = if (session.localOnly) {
            "localComicRead/${session.chapterId}"
        } else {
            "comicRead/${session.chapterId}"
        }
        runCatching { mainNavController.navigate(target) }
            .onSuccess { toastManager.showAsync("已恢复上次阅读") }
    }

    DisposableEffect(lifecycleOwner, clipboardAutoDetectEnabled) {
        if (!clipboardAutoDetectEnabled) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    clipboardScope.launch {
                        val clipEntry = clipboard.getClipEntry()
                        val clipText = clipEntry?.clipData?.getItemAt(0)?.text?.toString() ?: ""
                        if (clipText.isNotBlank() && clipText != lastClipboardText) {
                            lastClipboardText = clipText
                            val digits = clipText.filter { it.isDigit() }
                            if (digits.length in 3..12) {
                                val id = digits.toIntOrNull()
                                if (id != null && clipboardSession.shouldPrompt(id)) clipboardDetectedComicId = id
                            }
                        }
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // Resolve the repository only after the clipboard feature has actually detected an ID.
    LaunchedEffect(clipboardDetectedComicId) {
        val id = clipboardDetectedComicId ?: return@LaunchedEffect
        if (!clipboardSession.shouldPrompt(id)) {
            clipboardDetectedComicId = null
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            val outcome = runCatching { koin.get<ComicRepository>().getComicDetail(id) }
            // 与 detailLoader 相同：runCatching 会吞掉 CancellationException，
            // LaunchedEffect 取消时不能再弹「编码无效」。
            outcome.exceptionOrNull()?.let { error ->
                if (error is CancellationException) throw error
            }
            outcome.getOrNull()
        }
        when (result) {
            is NetWorkResult.Success -> {
                clipboardPreview = id to result.data
            }

            else -> {
                toastManager.showAsync("剪切板检测：漫画编码 ${id} 无效")
                clipboardDetectedComicId = null
            }
        }
    }

    LaunchedEffect(pendingNavComicId) {
        if (pendingNavComicId > 0) {
            mainNavController.navigate("comicDetail/$pendingNavComicId")
            pendingNavComicId = -1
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

    // 夜间 401 引导进本地模式。
    val nightLocalModePrompt: com.par9uet.jm.session.NightLocalModePrompt = getKoin().get()
    val localModeCoordinator: com.par9uet.jm.session.LocalModeCoordinator = getKoin().get()
    val localModeStatus: com.par9uet.jm.core.model.ConnectionModeStatus = getKoin().get()
    LaunchedEffect(localModeCoordinator, localModeStatus) {
        localModeStatus.isLocalModeFlow.collect { isLocal ->
            if (isLocal) {
                while (localModeStatus.isLocalMode) {
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        localModeCoordinator.exitLocalModeIfOffPeak()
                    }
                    kotlinx.coroutines.delay(60_000L)
                }
            }
        }
    }
    DisposableEffect(lifecycleOwner, localModeCoordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                clipboardScope.launch { localModeCoordinator.exitLocalModeIfOffPeak() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var nightLocalModePromptAccountId by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        nightLocalModePrompt.prompt.collect { accountId ->
            if (localModeCoordinator.isCurrentAccount(accountId)) nightLocalModePromptAccountId = accountId
        }
    }
    // 冷启动静默检查有结果且非新装/锁屏时，引导去「检查更新」下载。
    val autoUpdateChecker: com.par9uet.jm.update.AutoUpdateChecker = getKoin().get()
    val pendingAutoUpdate by autoUpdateChecker.prompt.collectAsState()
    val pendingRelease = pendingAutoUpdate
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
                    com.par9uet.jm.ui.screens.GlassConfirmDialog(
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
                            onAccept = { dontShowAgain ->
                                if (dontShowAgain) localSettingManager.dismissNsfwWarning()
                                onNsfwDismissed()
                            },
                            onDismiss = onNsfwDismissed,
                        )
                    }

                    if (tabletPromptPending && !showNsfwDialog) {
                        TabletLayoutPromptDialog(
                            visible = true,
                            onEnable = { localSettingManager.setTabletLayoutEnabled(true) },
                            onDisable = { localSettingManager.setTabletLayoutEnabled(false) },
                        )
                    }

                    if (pendingRelease != null && !showNsfwDialog && !tabletPromptPending) {
                        com.par9uet.jm.ui.screens.GlassConfirmDialog(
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

                    clipboardPreview?.let { (detectedId, comic) ->
                        ClipboardDetectedComicDialog(
                            visible = true,
                            comic = comic,
                            onDismiss = {
                                clipboardSession.dismiss(detectedId)
                                clipboardSession.dismiss(comic.id)
                                clipboardPreview = null
                                clipboardDetectedComicId = null
                            },
                            onNavigate = { id ->
                                clipboardPreview = null
                                clipboardDetectedComicId = null
                                pendingNavComicId = id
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
    onNavigate: (Int) -> Unit,
    remoteConfigPreferences: RemoteConfigPreferences = getKoin().get(),
    imageLoader: ImageLoader = com.par9uet.jm.ui.components.currentCoverImageLoader(),
) {
    val remoteHost by remoteConfigPreferences.remoteImageHost.collectAsState()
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
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = comic.name,
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (comic.authorList.isNotEmpty()) {
                        Text(
                            text = "作者：${comic.authorList.joinToString("、")}",
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (comic.tagList.isNotEmpty()) {
                        Text(
                            text = "标签：${comic.tagList.take(8).joinToString("、")}",
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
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
                TextButton(onClick = { onNavigate(comic.id) }) { Text("跳转详情") }
            }
        }
    }
}

private tailrec fun Context.findActivity(): MainActivity? {
    return when (this) {
        is MainActivity -> this
        is android.content.ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}

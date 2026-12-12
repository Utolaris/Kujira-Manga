package com.par9uet.jm.ui.screens

import android.content.ClipData
import com.par9uet.jm.ui.interaction.HierarchicalBackHandler
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import com.par9uet.jm.ui.components.MotionIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.par9uet.jm.ui.components.BackIconButton
import com.par9uet.jm.data.models.Comment
import com.par9uet.jm.session.SessionReadiness
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.components.ChapterMultiSelectDialog
import com.par9uet.jm.ui.components.CoverBlurredBackground
import com.par9uet.jm.ui.components.buildComicDetailText
import com.par9uet.jm.ui.glass.AppGlassTopBarDefaults
import com.par9uet.jm.ui.glass.GlassCaptureHost
import com.par9uet.jm.ui.glass.GlassModal
import com.par9uet.jm.ui.glass.GlassSurface
import com.par9uet.jm.ui.glass.GlassSurfaceStyle
import com.par9uet.jm.ui.models.LocalComicDetailLoader
import com.par9uet.jm.ui.models.LocalDetailEntry
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import com.par9uet.jm.ui.models.LocalTabletLayoutEnabled
import com.par9uet.jm.ui.glass.GlassBackdropFreezeEffect
import com.par9uet.jm.ui.interaction.detailEntryContent
import com.par9uet.jm.ui.interaction.motionEnabled
import com.par9uet.jm.ui.screens.tabScreen.FavoritesToolbarDefaults
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.viewModel.ComicTrackingViewModel
import com.par9uet.jm.ui.viewModel.ComicDetailViewModel
import com.par9uet.jm.utils.formatAlbumAddTimeDisplay
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinActivityViewModel

internal val ComicDetailHorizontalPadding = 10.dp
/** 详情页内容分区间距（header→tag 组、tag→评论等）。 */
internal val ComicDetailSectionSpacing = 16.dp
/** 详情进场动画前 62% 暂缓评论分页加载，避开转场首几帧竞争；设计参考 Hyper-PiliPlus。 */
internal const val DetailEntryHeavyWorkThreshold = 0.62f

internal fun shouldStartDetailHeavyWork(coverProgress: Float?, coverInFlight: Boolean): Boolean {
    if (coverProgress == null || !coverInFlight) return true
    return coverProgress >= DetailEntryHeavyWorkThreshold
}
@Composable
internal fun ComicInfoListItem(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    value: String,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AssistChip(
            border = null,
            modifier = Modifier
                .width(50.dp)
                .height(50.dp),
            colors = AssistChipDefaults.assistChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            onClick = {},
            label = {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        )
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ComicDetailScreen(
    id: Int,
    comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel(),
    trackingViewModel: ComicTrackingViewModel = koinActivityViewModel(),
) {
    val mainNavController = LocalMainNavController.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboard.current
    val scrollState = rememberScrollState()
    val commentGridState = rememberLazyGridState()
    val comicDetailState by comicDetailViewModel.comicDetailState.collectAsState()
    val collectState by comicDetailViewModel.collectComicState.collectAsState()
    val folderPicker by comicDetailViewModel.favoriteFolderPicker.collectAsState()
    // The activity-scoped ViewModel can still hold another comic for one composition frame while
    // a direct route change is starting. Never render a seed or toolbar title for that old id.
    val requestedComic = comicDetailState.data?.takeIf { it.id == id }
    val picker = folderPicker?.takeIf { it.comicId == requestedComic?.id }
    val authState by comicDetailViewModel.authState.collectAsState()
    val trackingState by trackingViewModel.state.collectAsState()
    LaunchedEffect(id, requestedComic?.comicChapterList) {
        trackingViewModel.bind(id, requestedComic?.comicChapterList.orEmpty().map { it.id })
    }
    val subscribe: () -> Unit = {
        if (authState == com.par9uet.jm.session.SessionReadiness.Unauthenticated) mainNavController.navigate("login")
        else trackingViewModel.toggle()
    }
    val detailEntry = LocalDetailEntry.current
    var commentsEntryReady by remember(id) {
        mutableStateOf(
            shouldStartDetailHeavyWork(
                coverProgress = detailEntry?.coverProgress,
                coverInFlight = detailEntry?.coverInFlight ?: false,
            ),
        )
    }
    LaunchedEffect(id, detailEntry) {
        if (!commentsEntryReady) {
            snapshotFlow {
                shouldStartDetailHeavyWork(
                    coverProgress = detailEntry?.coverProgress,
                    coverInFlight = detailEntry?.coverInFlight ?: false,
                )
            }.first { it }
            commentsEntryReady = true
        }
    }
    val commentLazyPagingItems = remember(id, comicDetailViewModel, commentsEntryReady) {
        if (commentsEntryReady) comicDetailViewModel.commentPager(id) else emptyFlow<PagingData<Comment>>()
    }.collectAsLazyPagingItems()
    // 返回详情页时后台刷新评论：缓存列表先原样显示（VM 侧 per-id cachedIn），
    // 等列表就绪再 refresh，新评论经 paging diff 从顶部插入、旧评论下移。
    // rememberSaveable 跨导航存活，用于区分「首次进入」（等初始加载即可）和「返回」。
    var commentsLoadedOnce by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(id, commentsEntryReady) {
        if (!commentsEntryReady) return@LaunchedEffect
        snapshotFlow { commentLazyPagingItems.loadState.refresh to commentLazyPagingItems.itemCount }
            .first { (refresh, count) -> refresh is LoadState.NotLoading && count > 0 }
        if (commentsLoadedOnce) {
            commentLazyPagingItems.refresh()
        }
        commentsLoadedOnce = true
    }
    val commentInputFocusRequester = remember { FocusRequester() }
    var showDownloadChapterDialog by remember { mutableStateOf(false) }
    var showTitleDialog by remember { mutableStateOf(false) }
    var selectedChapterIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var replyComment by remember(id) { mutableStateOf<Comment?>(null) }
    var detailBottomState by remember(id) { mutableStateOf(DetailBottomModeState()) }
    var commentFocusRequestTick by remember(id) { mutableIntStateOf(0) }
    var showCoverDetailDialog by remember { mutableStateOf(false) }
    var coverDetailInfoText by remember { mutableStateOf("") }
    var coverDetailLoading by remember { mutableStateOf(false) }
    com.par9uet.jm.ui.interaction.BlockDetailDrag(
        picker != null || showDownloadChapterDialog || showTitleDialog || showCoverDetailDialog ||
            detailBottomState.mode == DetailBottomMode.COMMENT,
    )
    val coverDetailScope = rememberCoroutineScope()
    val comicDetailLoader = LocalComicDetailLoader.current

    fun enterCommentMode() {
        replyComment = null
        detailBottomState = detailBottomState.enterComment()
        commentFocusRequestTick++
    }

    fun enterReplyMode(comment: Comment) {
        replyComment = comment
        detailBottomState = detailBottomState.enterReply(comment.id)
        commentFocusRequestTick++
    }

    fun exitCommentMode() {
        replyComment = null
        detailBottomState = detailBottomState.cancel()
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun requireLogin(action: () -> Unit) {
        if (authState == SessionReadiness.Unauthenticated) {
            mainNavController.navigate("login")
        } else {
            action()
        }
    }

    fun toggleFavorite(comic: Comic) = requireLogin {
        if (comic.isCollect) comicDetailViewModel.unCollect(comic.id)
        else comicDetailViewModel.collect(comic.id)
    }

    DisposableEffect(id, comicDetailViewModel) {
        onDispose { comicDetailViewModel.dismissFavoriteFolderPicker(id) }
    }

    fun searchTag(tag: String) {
        mainNavController.navigate("comicSearchResult/${Uri.encode(tag)}")
    }

    LaunchedEffect(id) {
        if (comicDetailState.data?.id != id) {
            comicDetailViewModel.getComicDetail(id)
        }
    }
    val navigationBarInset = with(LocalDensity.current) {
        WindowInsets.navigationBars.getBottom(this).toDp()
    }
    val statusBarInset = with(LocalDensity.current) {
        // 阅读器退出时状态栏可能仍隐藏；首帧就为顶部按钮和正文保留完整空间。
        WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp()
    }
    val detailTopContentPadding = statusBarInset + AppGlassTopBarDefaults.ContentHeight
    // 顶部浮动玻璃钮（50dp）底边到下方 header 内容的间距，与封面块到 tag 组的 16dp 一致。
    val detailHeaderTopPadding = statusBarInset + FavoritesToolbarDefaults.outerMargin +
        FavoritesToolbarDefaults.controlHeight + ComicDetailSectionSpacing
    val detailBarHeight = 64.dp
    val detailBarBottomPadding = 8.dp + navigationBarInset
    // 手机底栏是通栏玻璃条，内容需要让出整条高度；平板底栏是左下阅读 + 右下四操作
    // 两组悬浮玻璃，不必再预留一整条底栏，否则评论滑到底会露出大块主题背景「白框」。
    val tabletEnabled = LocalTabletLayoutEnabled.current
    val windowSize = LocalWindowInfo.current.containerSize
    val windowWidthDp = with(LocalDensity.current) { windowSize.width.toDp() }
    val isTabletChrome = with(LocalDensity.current) {
        useDetailColumns(tabletEnabled, windowWidthDp, windowSize.height.toDp())
    }
    val useSplitBottomBar = useSplitTabletBottomBar(tabletEnabled, windowWidthDp)

    // Back closes the composer in COMMENT mode and exits the detail in ACTIONS mode.
    HierarchicalBackHandler(enabled = detailBottomState.mode == DetailBottomMode.COMMENT) {
        exitCommentMode()
    }
    LaunchedEffect(detailBottomState.mode, commentFocusRequestTick) {
        if (detailBottomState.mode == DetailBottomMode.COMMENT) {
            keyboardController?.show()
            commentInputFocusRequester.requestFocus()
        }
    }

    val displayedColumns = isTabletChrome
    val detailContentBottomPadding = detailBarHeight + detailBarBottomPadding
    val detailBodyBottomInset = detailLayoutBottomInset(useSplitBottomBar,
        detailBottomState.mode == DetailBottomMode.COMMENT, navigationBarInset, detailBarHeight)
    GlassCaptureHost(
        modifier = Modifier.fillMaxSize(),
        sourceContent = {
            when {
                comicDetailState.isError && comicDetailState.data == null -> {
                    ComicDetailErrorPage(
                        errorMessage = comicDetailState.errorMsg,
                        onRetry = { comicDetailViewModel.getComicDetail(id) },
                        onBack = { mainNavController.popBackStack() },
                        modifier = Modifier.padding(top = detailTopContentPadding).detailEntryContent(),
                    )
                }
                requestedComic == null -> {
                    ComicDetailSkeleton(id = id, headerTopPadding = detailHeaderTopPadding,
                        bottomReserved = detailBodyBottomInset, twoColumns = displayedColumns)
                }
                else -> {
                    val comic = requestedComic
                        // 详情页不做整页下拉刷新：平板上与内嵌评论 LazyGrid 嵌套滚动会崩溃，
                        // 手机上则只是重复请求 getComicDetail。
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val isTabletLayout = displayedColumns
                            val viewportHeight = maxHeight
                            val compactCoverWidth = compactDetailCoverWidth(tabletEnabled, minOf(maxWidth, 840.dp))
                            if (tabletEnabled) {
                                CoverBlurredBackground(comic.id, LocalRemoteImageHost.current, Modifier.fillMaxSize())
                                ComicDetailAdaptiveLayout(
                                    twoColumns = isTabletLayout,
                                    headerTopPadding = detailHeaderTopPadding,
                                    bottomReserved = detailBodyBottomInset,
                                    scrollState = scrollState,
                                    cover = { ComicDetailCover(comic, it) },
                                    metadata = {
                                        ComicMetadataContent(
                                            comic,
                                            compact = !isTabletLayout,
                                            trackingState = trackingState,
                                            onSubscribe = subscribe,
                                            onTagSearch = ::searchTag,
                                            onTitleClick = { showTitleDialog = true },
                                            onCopyId = {
                                                coverDetailScope.launch {
                                                    clipboard.setClipEntry(
                                                        ClipEntry(ClipData.newPlainText("text", comic.id.toString())),
                                                    )
                                                    comicDetailViewModel.toast("已复制漫画编码：JM${comic.id}")
                                                }
                                            },
                                            onShowDetail = {
                                                coverDetailLoading = true
                                                showCoverDetailDialog = true
                                                coverDetailScope.launch {
                                                    coverDetailInfoText = buildComicDetailText(
                                                        comicDetailLoader,
                                                        comic.id,
                                                    )
                                                    coverDetailLoading = false
                                                }
                                            },
                                        )
                                    },
                                    body = {
                                        Column(Modifier.detailEntryContent(), verticalArrangement = Arrangement.spacedBy(ComicDetailSectionSpacing)) {
                                            ComicTagSection(comic, isLoading = comicDetailState.isLoading)
                                            ComicCommentContent(
                                                commentLazyPagingItems = commentLazyPagingItems,
                                                gridState = commentGridState,
                                                authState = authState,
                                                onLogin = { mainNavController.navigate("login") },
                                                onReply = ::enterReplyMode,
                                                modifier = Modifier.fillMaxWidth().heightIn(max = viewportHeight),
                                                listBottomPadding = 72.dp + detailBarBottomPadding,
                                                publishDateText = formatAlbumAddTimeDisplay(comic.addTime),
                                            )
                                        }
                                    },
                                )
                            } else {
                                // 手机: animeko 式紧凑 header——小封面 + 标题在右,
                                // 背景从顶栏后方覆盖到标签末尾，随封面/标签一起滚走；评论保持页面纯色。
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 840.dp)
                                        // 平板上单栏（竖屏/分屏）限宽居中，避免封面被拉成满屏；手机保持满宽。
                                        .fillMaxWidth(if (tabletEnabled) detailReadingColumnWidth(true, maxWidth) / maxWidth else 1f)
                                        .align(Alignment.TopCenter)
                                        .fillMaxHeight()
                                        .verticalScroll(scrollState)
                                        .padding(bottom = detailContentBottomPadding),
                                    verticalArrangement = Arrangement.spacedBy(ComicDetailSectionSpacing),
                                ) {
                                    PhoneDetailBackdrop(
                                        background = {
                                            CoverBlurredBackground(comic.id, LocalRemoteImageHost.current, Modifier.matchParentSize(), imageAspectRatio = .75f)
                                        },
                                        header = {
                                            Column(
                                                modifier = Modifier.padding(top = detailHeaderTopPadding),
                                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .padding(horizontal = ComicDetailHorizontalPadding + 6.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                ) {
                                                    ComicDetailCover(
                                                        comic = comic,
                                                        // 120dp 沿对角线放大 1.5 倍: 180dp 宽 / 240dp 高
                                                        modifier = Modifier.width(compactCoverWidth),
                                                    )
                                                    Column(
                                                        modifier = Modifier.detailEntryContent(horizontal = true),
                                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        ComicTitleAndAuthors(
                                                            comic = comic,
                                                            onTagSearch = ::searchTag,
                                                            titleMaxLines = 3,
                                                            onTitleClick = { showTitleDialog = true },
                                                        )
                                                        ComicCompactStatsRow(comic)
                                                        // JM 编号移到浏览量下方，点击复制保留
                                                        ComicJmIdLabel(
                                                            comicId = comic.id,
                                                            onClick = {
                                                                coverDetailScope.launch {
                                                                    clipboard.setClipEntry(
                                                                        ClipEntry(ClipData.newPlainText("text", comic.id.toString())),
                                                                    )
                                                                    comicDetailViewModel.toast("已复制漫画编码：JM${comic.id}")
                                                                }
                                                            },
                                                        )
                                                        ComicSubscriptionButton(comic.id, trackingState, subscribe)
                                                    }
                                                }
                                            }
                                        },
                                        tags = {
                                            Box(Modifier.padding(horizontal = ComicDetailHorizontalPadding).detailEntryContent()) {
                                                ComicTagSection(comic, isLoading = comicDetailState.isLoading)
                                            }
                                        },
                                    )
                                    Column(
                                        modifier = Modifier.padding(horizontal = ComicDetailHorizontalPadding).detailEntryContent(),
                                        verticalArrangement = Arrangement.spacedBy(ComicDetailSectionSpacing),
                                    ) {
                                        ComicCommentContent(
                                            commentLazyPagingItems = commentLazyPagingItems,
                                            gridState = commentGridState,
                                            authState = authState,
                                            onLogin = { mainNavController.navigate("login") },
                                            onReply = ::enterReplyMode,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = viewportHeight),
                                            listBottomPadding = detailBarHeight + detailBarBottomPadding + 24.dp,
                                            publishDateText = formatAlbumAddTimeDisplay(comic.addTime),
                                        )
                                    }
                                }
                            }
                        }

                }
            }
        },
        overlayContent = {
            GlassBackdropFreezeEffect(active = detailEntry?.coverInFlight == true)
            val comic = requestedComic
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // 顶栏整体去除（对齐 animeko 透明顶栏）：只保留左右两个浮动玻璃钮,
                // 样式复用收藏夹顶栏左上角同步按钮的单钮设计
                // （GlassSurface 50dp + cornerRadius 25dp, FavoritesToolbarDefaults.controlHeight）。
                GlassSurface(
                    surfaceId = "comic-detail-back",
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = FavoritesToolbarDefaults.outerMargin, top = statusBarInset + FavoritesToolbarDefaults.outerMargin)
                        .size(FavoritesToolbarDefaults.controlHeight),
                    style = GlassSurfaceStyle(cornerRadius = 25.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BackIconButton()
                    }
                }
                GlassSurface(
                    surfaceId = "comic-detail-comment-toggle",
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = FavoritesToolbarDefaults.outerMargin, top = statusBarInset + FavoritesToolbarDefaults.outerMargin)
                        .size(FavoritesToolbarDefaults.controlHeight),
                    style = GlassSurfaceStyle(cornerRadius = 25.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        // 48dp 热区与 BackIconButton 一致，两枚图标在玻璃圆内等大居中
                        IconButton(
                            onClick = {
                                when {
                                    detailBottomState.mode == DetailBottomMode.COMMENT -> exitCommentMode()
                                    authState == SessionReadiness.Authenticated -> enterCommentMode()
                                    authState == SessionReadiness.Unauthenticated ->
                                        mainNavController.navigate("login")
                                }
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (detailBottomState.mode == DetailBottomMode.COMMENT) Icons.Rounded.Close
                                else Icons.Outlined.ChatBubbleOutline,
                                contentDescription = if (detailBottomState.mode == DetailBottomMode.COMMENT) "返回" else "评论",
                            )
                        }
                    }
                }
                if (comic != null) {
                    val barDuration = if (motionEnabled()) 160 else 0
                    AnimatedContent(
                        targetState = detailBottomState.mode,
                        transitionSpec = {
                            fadeIn(tween(barDuration)) togetherWith fadeOut(tween(barDuration))
                        },
                        modifier = Modifier.fillMaxSize(),
                        label = "comic-detail-bottom-mode",
                    ) { targetMode ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = detailBarBottomPadding),
                        ) {
                            when (targetMode) {
                                DetailBottomMode.ACTIONS -> if (useSplitBottomBar) {
                                    ComicDetailTabletBottomBar(
                                        modifier = Modifier
                                            .fillMaxSize(),
                                        barHeight = detailBarHeight,
                                        comic = comic,
                                        collectEnabled = !collectState.isLoading &&
                                            authState != SessionReadiness.Restoring && authState != SessionReadiness.Unknown,
                                        lastReadChapterId = comicDetailViewModel.lastReadChapterId(comic),
                                        onCollect = { toggleFavorite(comic) },
                                        onChooseFavoriteFolder = {
                                            requireLogin { comicDetailViewModel.openFavoriteFolderPicker(comic.id) }
                                        },
                                        onRelated = { mainNavController.navigate("comicRelate") },
                                        onDownload = {
                                            if (comic.comicChapterList.isEmpty()) {
                                                comicDetailViewModel.downloadComic(comic)
                                            } else {
                                                selectedChapterIds = comic.comicChapterList.map { it.id }.toSet()
                                                showDownloadChapterDialog = true
                                            }
                                        },
                                        onRead = { targetId ->
                                            val historyId = comic.seriesId.toIntOrNull()
                                                ?.takeIf { it > 0 && it != comic.id }
                                                ?: comic.id
                                            mainNavController.navigate("comicRead/$targetId?historyId=$historyId")
                                        },
                                        onChapters = {
                                            val currentChapterId =
                                                comicDetailViewModel.lastReadChapterId(comic) ?: -1
                                            mainNavController.navigate(
                                                "comicChapter?currentChapterId=$currentChapterId"
                                            )
                                        },
                                    )
                                } else {
                                    ComicDetailBottomBar(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .widthIn(max = 600.dp)
                                            .fillMaxWidth()
                                            .height(detailBarHeight),
                                        comic = comic,
                                        collectEnabled = !collectState.isLoading &&
                                            authState != SessionReadiness.Restoring && authState != SessionReadiness.Unknown,
                                        lastReadChapterId = comicDetailViewModel.lastReadChapterId(comic),
                                        onCollect = { toggleFavorite(comic) },
                                        onChooseFavoriteFolder = {
                                            requireLogin { comicDetailViewModel.openFavoriteFolderPicker(comic.id) }
                                        },
                                        onRelated = { mainNavController.navigate("comicRelate") },
                                        onDownload = {
                                            if (comic.comicChapterList.isEmpty()) {
                                                comicDetailViewModel.downloadComic(comic)
                                            } else {
                                                selectedChapterIds = comic.comicChapterList.map { it.id }.toSet()
                                                showDownloadChapterDialog = true
                                            }
                                        },
                                        onRead = { targetId ->
                                            val historyId = comic.seriesId.toIntOrNull()
                                                ?.takeIf { it > 0 && it != comic.id }
                                                ?: comic.id
                                            mainNavController.navigate("comicRead/$targetId?historyId=$historyId")
                                        },
                                        onChapters = {
                                            val currentChapterId =
                                                comicDetailViewModel.lastReadChapterId(comic) ?: -1
                                            mainNavController.navigate(
                                                "comicChapter?currentChapterId=$currentChapterId"
                                            )
                                        },
                                    )
                                }

                                DetailBottomMode.COMMENT -> CommentComposer(
                                    comicId = comic.id,
                                    authState = authState,
                                    replyComment = replyComment,
                                    onCancel = ::exitCommentMode,
                                    commentLazyPagingItems = commentLazyPagingItems,
                                    commentInputFocusRequester = commentInputFocusRequester,
                                    comicDetailViewModel = comicDetailViewModel,
                                    onLogin = { mainNavController.navigate("login") },
                                    onSuccess = ::exitCommentMode,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .widthIn(max = 600.dp)
                                        .fillMaxWidth()
                                        .padding(horizontal = ComicDetailHorizontalPadding),
                                    surfaceIdPrefix = "comic-detail-comment",
                                )
                            }
                    }
                }
            }
            if (picker != null && comic != null) {
                FavoriteFolderDialog(
                    folders = picker.folders,
                    moving = comic.isCollect,
                    isLoading = picker.isLoading,
                    isSubmitting = picker.isSubmitting,
                    errorMessage = picker.errorMessage,
                    onChoose = { folderId -> comicDetailViewModel.collectToFolder(id, folderId) },
                    onRetry = { comicDetailViewModel.openFavoriteFolderPicker(id) },
                    onDismiss = { comicDetailViewModel.dismissFavoriteFolderPicker(id) },
                )
            }
            if (showDownloadChapterDialog && comic != null) {
                ChapterMultiSelectDialog(
                    title = "选择缓存章节",
                    chapters = comic.comicChapterList,
                    selectedChapterIds = selectedChapterIds,
                    onSelectedChange = { selectedChapterIds = it },
                    onDismiss = { showDownloadChapterDialog = false },
                    confirmText = "开始缓存",
                    onConfirm = {
                        val selectedChapters = comic.comicChapterList.filter {
                            it.id in selectedChapterIds
                        }
                        comicDetailViewModel.downloadChapters(comic, selectedChapters)
                        showDownloadChapterDialog = false
                    },
                    surfaceId = "comic-detail-chapter-cache-glass",
                )
            }
            GlassModal(
                visible = showTitleDialog,
                onDismissRequest = { showTitleDialog = false },
                surfaceId = "comic-detail-title-glass",
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "标题",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 长按可选中全文复制
                    SelectionContainer {
                        Text(
                            text = requestedComic?.name.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            lineHeight = 1.5.em,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            GlassModal(
                visible = showCoverDetailDialog,
                onDismissRequest = { showCoverDetailDialog = false },
                surfaceId = "comic-detail-cover-detail-glass",
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "漫画详情 (JM${comic?.id ?: ""})",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    if (coverDetailLoading) {
                        Text("加载中...")
                    } else {
                        Text(
                            text = coverDetailInfoText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 400.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        TextButton(onClick = { showCoverDetailDialog = false }) { Text("关闭") }
                        TextButton(onClick = {
                            coverDetailScope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("text", coverDetailInfoText))
                                )
                                comicDetailViewModel.toast("已复制详情信息")
                            }
                        }) { Text("复制") }
                    }
                }
            }
            }
        },
    )
}

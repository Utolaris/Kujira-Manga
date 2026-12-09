package com.par9uet.jm.ui.screens.tabScreen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.par9uet.jm.ui.glass.AppGlassTopBar
import com.par9uet.jm.ui.glass.AppGlassTopBarDefaults
import com.par9uet.jm.ui.glass.GlassAnchoredMenu
import com.par9uet.jm.ui.glass.GlassMenuAlignment
import com.par9uet.jm.ui.glass.GlassMenuDivider
import com.par9uet.jm.ui.glass.GlassMenuItem
import com.par9uet.jm.ui.glass.GlassCaptureHost
import com.par9uet.jm.ui.glass.GlassStyle
import com.par9uet.jm.ui.glass.rememberGlassAnchoredMenuState
import com.par9uet.jm.favorites.model.FavoritesIntent
import com.par9uet.jm.favorites.presentation.FavoritesViewModel
import com.par9uet.jm.ui.interaction.ScrollAwareNavigationState
import com.par9uet.jm.ui.interaction.motionEnabled
import com.par9uet.jm.ui.screens.TabletLayoutMinWidth
import com.par9uet.jm.ui.interaction.PullDownSearchIndicator
import com.par9uet.jm.ui.interaction.rememberPullDownActionState
import com.par9uet.jm.session.SessionReadiness
import com.par9uet.jm.ui.navigation.MainTab
import com.par9uet.jm.ui.navigation.NavigationMotion
import com.par9uet.jm.ui.navigation.shouldIgnoreTabSelection
import com.par9uet.jm.ui.screens.HomeScreen
import com.par9uet.jm.ui.screens.HomeGlassTopBar
import com.par9uet.jm.ui.screens.FavoritesModalHost
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.models.LocalTabletLayoutEnabled
import com.par9uet.jm.ui.components.LocalCoverWorkActive
import com.par9uet.jm.ui.components.isCoverPageVisible
import com.par9uet.jm.ui.screens.resolveHomeCategoryTitle
import com.par9uet.jm.ui.screens.UserCollectComicScreen
import com.par9uet.jm.ui.screens.UserScreen
import com.par9uet.jm.ui.viewModel.HomeViewModel
import com.par9uet.jm.ui.viewModel.UserViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun TabScreen(
    tabName: String,
    homeViewModel: HomeViewModel = koinActivityViewModel(),
    favoritesViewModel: FavoritesViewModel = koinActivityViewModel(),
    userViewModel: UserViewModel = koinActivityViewModel(),
) {
    val mainNavController = LocalMainNavController.current
    val authState by userViewModel.authState.collectAsState()
    val isAuthenticated = authState == SessionReadiness.Authenticated
    val canShowAuthenticatedUi = authState != SessionReadiness.Unauthenticated
    val homeState by homeViewModel.homeState.collectAsState()
    val hasUnreadNotifications by homeViewModel.hasUnreadNotifications.collectAsState()
    val homeTitle = resolveHomeCategoryTitle(homeState.categories, homeState.selectedCategoryId)
    val onHomeSearch = { mainNavController.navigate("comicSearch") }
    val onHomeDownload = { mainNavController.navigate("download") }
    val onHomeWeekly = { mainNavController.navigate("comicRecommend") }
    val onHomeExtract = { mainNavController.navigate("extractCode") }
    val onHomeSign = {
        when (authState) {
            SessionReadiness.Authenticated -> mainNavController.navigate("sign")
            SessionReadiness.Unauthenticated -> mainNavController.navigate("login")
            SessionReadiness.Unknown,
            SessionReadiness.Restoring -> Unit
        }
    }
    val initialTab = MainTab.fromRoute(tabName) ?: MainTab.Home
    val pagerState = rememberPagerState(
        initialPage = initialTab.index,
        pageCount = { MainTab.ordered.size },
    )
    val coroutineScope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val homePullDownState = rememberPullDownActionState()
    val favoritesPullDownState = rememberPullDownActionState()
    val homeCategoryMenuState = rememberGlassAnchoredMenuState()
    val homeMoreMenuState = rememberGlassAnchoredMenuState()
    val favoritesFolderMenuState = rememberGlassAnchoredMenuState()
    val favoritesState by favoritesViewModel.folderUiState.collectAsState()
    val selectedFavoriteFolderId = favoritesState.selectedFolderId
    val favoriteFolderList = favoritesState.folders

    // Only one programmatic pager animation may run at a time; the last click wins.
    var tabNavigationJob by remember { mutableStateOf<Job?>(null) }
    var tabNavigationGeneration by remember { mutableIntStateOf(0) }
    // While a programmatic animation is active, the bottom bar shows its target page.
    var pendingTargetPage by remember { mutableIntStateOf(-1) }
    val selectedTab = MainTab.fromIndex(
        when {
            pendingTargetPage >= 0 -> pendingTargetPage
            pagerState.isScrollInProgress -> pagerState.currentPage
            else -> pagerState.settledPage
        }
    )

    LaunchedEffect(selectedTab) {
        homeCategoryMenuState.dismiss()
        homeMoreMenuState.dismiss()
        favoritesFolderMenuState.dismiss()
    }

    fun selectTab(tab: MainTab) {
        val targetIndex = tab.index
        if (shouldIgnoreTabSelection(
                settledPage = pagerState.settledPage,
                pendingTargetPage = pendingTargetPage.takeIf { it >= 0 },
                isScrollInProgress = pagerState.isScrollInProgress,
                requestedPage = targetIndex,
            )
        ) {
            return
        }
        tabNavigationJob?.cancel()
        pendingTargetPage = targetIndex
        val generation = ++tabNavigationGeneration
        tabNavigationJob = coroutineScope.launch {
            try {
                val distance = kotlin.math.abs(targetIndex - pagerState.currentPage)
                if (distance > 1 || !motionEnabled()) {
                    pagerState.scrollToPage(targetIndex)
                } else {
                    pagerState.animateScrollToPage(
                        page = targetIndex,
                        animationSpec = NavigationMotion.MainTabAnimationSpec,
                    )
                }
            } finally {
                // Only the latest click may clear the pending target; superseded jobs must
                // leave the newer target untouched.
                if (tabNavigationGeneration == generation) {
                    pendingTargetPage = -1
                }
            }
        }
    }

    LaunchedEffect(pagerState.settledPage, authState) {
        if (pagerState.settledPage == MainTab.Collect.index && authState == SessionReadiness.Unauthenticated) {
            mainNavController.navigate("login")
        }
    }

    // TabScreen reports visibility and authentication transitions; Favorites owns the policy
    // and decides whether those transitions should start a sync.
    LaunchedEffect(pagerState.settledPage) {
        favoritesViewModel.onIntent(
            if (pagerState.settledPage == MainTab.Collect.index) {
                FavoritesIntent.Entered
            } else {
                FavoritesIntent.Left
            }
        )
        if (pagerState.settledPage != MainTab.Collect.index) {
            favoritesFolderMenuState.dismiss()
            keyboardController?.hide()
        }
    }
    LaunchedEffect(isAuthenticated) {
        favoritesViewModel.onIntent(FavoritesIntent.AccountStateChanged(isAuthenticated))
    }

    BoxWithConstraints {
        // 平板模式由设置开关决定（首次安装会询问）；组合根 ProvideTabletLayout 统一注入。
        val useNavigationRail = LocalTabletLayoutEnabled.current
        // 导航按钮（首页/收藏/设置）是否隐藏：未显式设置时跟随平板布局——平板默认隐藏。
        val miscSettings by homeViewModel.misc.collectAsState()
        val hideNavigation = miscSettings.hideNavigationButtons ?: useNavigationRail
        val wideSettingsLayout = useNavigationRail && maxWidth >= TabletLayoutMinWidth && maxWidth > maxHeight
        val gridRailStartPadding by animateDpAsState(
            if (useNavigationRail && !hideNavigation) TabletFloatingNavDefaults.settingsHorizontalInset else 12.dp,
            tween(if (motionEnabled()) 240 else 0), label = "grid-rail-start-padding",
        )
        val collectRailStartPadding by animateDpAsState(
            if (useNavigationRail && !hideNavigation) TabletFloatingNavDefaults.settingsHorizontalInset else 14.dp,
            tween(if (motionEnabled()) 240 else 0), label = "collect-rail-start-padding",
        )
        // Portrait uses the available width; only an enabled floating rail needs left clearance.
        val settingsStartPadding by animateDpAsState(
            if (useNavigationRail && (wideSettingsLayout || !hideNavigation)) TabletFloatingNavDefaults.settingsHorizontalInset else 16.dp,
            tween(if (motionEnabled()) 240 else 0), label = "settings-start-padding",
        )
        val settingsEndPadding by animateDpAsState(
            if (wideSettingsLayout) TabletFloatingNavDefaults.settingsHorizontalInset else 16.dp,
            tween(if (motionEnabled()) 240 else 0), label = "settings-end-padding",
        )
        val navigationVisibility = remember(useNavigationRail, selectedTab) {
            ScrollAwareNavigationState(coroutineScope)
        }
        DisposableEffect(navigationVisibility, hideNavigation) {
            onDispose { navigationVisibility.dispose() }
        }
        val anchoredMenuMaxHeight = maxHeight * 0.56f
        val glassStyle = GlassStyle.Default
        val navigationBarInset = with(LocalDensity.current) {
            WindowInsets.navigationBars.getBottom(this).toDp()
        }
        val statusBarInset = with(LocalDensity.current) {
            WindowInsets.statusBars.getTop(this).toDp()
        }
        // 玻璃顶栏叠在内容之上，滚动区需要预留 chrome 高度（手机/平板一致）。
        val homeTopContentPadding =
            statusBarInset + AppGlassTopBarDefaults.ContentHeight + 12.dp
        val favoritesTopContentPadding =
            statusBarInset + FavoritesToolbarDefaults.toolbarHeight +
                FavoritesToolbarDefaults.outerMargin * 2
        val settingsTopContentPadding =
            statusBarInset + AppGlassTopBarDefaults.ContentHeight
        val contentBottomPadding =
            if (useNavigationRail || hideNavigation) {
                // 平板或隐藏导航时只保留系统手势区，内容不再给玻璃底栏让位。
                navigationBarInset
            } else {
                glassStyle.barHeight + glassStyle.outerMargin + navigationBarInset
            }

        val pagerContent: @Composable (Modifier) -> Unit = { pagerModifier ->
            HorizontalPager(
                state = pagerState,
                modifier = pagerModifier,
                key = { page -> MainTab.fromIndex(page).route },
                // There are only three primary pages; retain them to preserve scroll and
                // paging composition state without recreating work on every tab switch.
                beyondViewportPageCount = MainTab.ordered.lastIndex,
                userScrollEnabled = true,
            ) { page ->
                val coverWorkActive by remember(pagerState, page) {
                    derivedStateOf {
                        isCoverPageVisible(page, pagerState.currentPage, pagerState.currentPageOffsetFraction)
                    }
                }
                CompositionLocalProvider(LocalCoverWorkActive provides coverWorkActive) {
                    when (MainTab.fromIndex(page)) {
                        MainTab.Home -> HomeScreen(
                            isActive = selectedTab == MainTab.Home,
                            topContentPadding = homeTopContentPadding,
                            bottomContentPadding = contentBottomPadding,
                            startContentPadding = gridRailStartPadding,
                            pullDownState = homePullDownState,
                            onPullDownSearch = onHomeSearch,
                        )
                        MainTab.Collect -> if (canShowAuthenticatedUi) {
                            UserCollectComicScreen(
                                favoritesViewModel = favoritesViewModel,
                                pullDownState = favoritesPullDownState,
                                topContentPadding = favoritesTopContentPadding,
                                bottomContentPadding = contentBottomPadding,
                                startContentPadding = collectRailStartPadding,
                            )
                        }
                        MainTab.Settings -> UserScreen(
                            topContentPadding = settingsTopContentPadding,
                            bottomContentPadding = contentBottomPadding,
                            startContentPadding = settingsStartPadding,
                            endContentPadding = settingsEndPadding,
                        )
                    }
                }
            }
        }

        // 手机/平板共用玻璃 chrome；差别只在侧栏 vs 底栏。
        val glassChrome: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize()) {
                if (selectedTab == MainTab.Home) {
                    HomeGlassTopBar(
                        title = homeTitle,
                        statusBarInset = statusBarInset,
                        categoryMenuState = homeCategoryMenuState,
                        moreMenuState = homeMoreMenuState,
                        modifier = Modifier.align(Alignment.TopCenter),
                        onSearch = onHomeSearch,
                        onDownload = onHomeDownload,
                        onNotifications = { mainNavController.navigate("notifications") },
                        hasUnreadNotifications = hasUnreadNotifications,
                    )
                    PullDownSearchIndicator(
                        state = homePullDownState,
                        surfaceId = "home-pull-search-indicator",
                        topOffset = statusBarInset + AppGlassTopBarDefaults.ContentHeight,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                } else if (selectedTab == MainTab.Collect && canShowAuthenticatedUi) {
                    FavoritesVariableGlassTopBar(
                        statusBarInset = statusBarInset,
                        favoritesViewModel = favoritesViewModel,
                        folderMenuState = favoritesFolderMenuState,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                    PullDownSearchIndicator(
                        state = favoritesPullDownState,
                        surfaceId = "favorites-pull-search-indicator",
                        topOffset = statusBarInset + FavoritesToolbarDefaults.toolbarHeight,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                } else if (selectedTab == MainTab.Settings) {
                    AppGlassTopBar(
                        surfaceId = "primary-settings-top-bar",
                        statusBarInset = statusBarInset,
                        title = {
                            Text(
                                modifier = Modifier.padding(start = 4.dp),
                                text = "设置",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                    )
                }
                if (!useNavigationRail && !hideNavigation) {
                    BottomNavigationBarComponent(
                        selectedTab = selectedTab,
                        onTabSelected = ::selectTab,
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter),
                        navigationBarInset = navigationBarInset,
                        indicatorPosition = {
                            pagerState.currentPage + pagerState.currentPageOffsetFraction
                        },
                    )
                }
                if (selectedTab == MainTab.Home) {
                    GlassAnchoredMenu(
                        state = homeCategoryMenuState,
                        surfaceId = "home-category-glass-menu",
                        alignment = GlassMenuAlignment.START,
                        width = 260.dp,
                        menuMaxHeight = anchoredMenuMaxHeight,
                    ) {
                        homeState.categories.forEach { category ->
                            GlassMenuItem(
                                text = category.title,
                                selected = category.id == homeState.selectedCategoryId,
                                onClick = {
                                    homeCategoryMenuState.dismiss()
                                    homeViewModel.selectHomeCategory(category.id)
                                },
                            )
                        }
                    }
                    GlassAnchoredMenu(
                        state = homeMoreMenuState,
                        surfaceId = "home-more-glass-menu",
                        alignment = GlassMenuAlignment.END,
                        // 图标 + 两个汉字；大字体时仅增加文字所需宽度。
                        width = with(LocalDensity.current) { 96.dp + 32.sp.toDp() },
                        menuMaxHeight = 280.dp,
                    ) {
                        GlassMenuItem(
                            text = "食堂",
                            leadingIcon = Icons.Default.Restaurant,
                            onClick = {
                                homeMoreMenuState.dismiss()
                                mainNavController.navigate("dinner")
                            },
                        )
                        GlassMenuItem(
                            text = "每周",
                            leadingIcon = Icons.Default.Star,
                            onClick = {
                                homeMoreMenuState.dismiss()
                                onHomeWeekly()
                            },
                        )
                        GlassMenuItem(
                            text = "提取",
                            leadingIcon = Icons.Default.Password,
                            onClick = {
                                homeMoreMenuState.dismiss()
                                onHomeExtract()
                            },
                        )
                        GlassMenuItem(
                            text = "签到",
                            leadingIcon = Icons.Default.CalendarMonth,
                            onClick = {
                                homeMoreMenuState.dismiss()
                                onHomeSign()
                            },
                        )
                    }
                } else if (selectedTab == MainTab.Collect && canShowAuthenticatedUi) {
                    GlassAnchoredMenu(
                        state = favoritesFolderMenuState,
                        surfaceId = "favorites-folder-glass-menu",
                        alignment = GlassMenuAlignment.CENTER,
                        width = 260.dp,
                        menuMaxHeight = anchoredMenuMaxHeight,
                    ) {
                        GlassMenuItem(
                            text = "全部收藏",
                            leadingIcon = Icons.Rounded.Bookmarks,
                            selected = selectedFavoriteFolderId == 0,
                            onClick = {
                                favoritesFolderMenuState.dismiss()
                                favoritesViewModel.onIntent(FavoritesIntent.FolderSelected(0))
                            },
                        )
                        favoriteFolderList.entries
                            .filter { it.key != "0" }
                            .forEach { (folderId, folderName) ->
                                val numericFolderId = folderId.toIntOrNull()
                                    ?: return@forEach
                                GlassMenuItem(
                                    text = folderName,
                                    leadingIcon = Icons.Rounded.Folder,
                                    selected = selectedFavoriteFolderId == numericFolderId,
                                    onClick = {
                                        favoritesFolderMenuState.dismiss()
                                        favoritesViewModel.onIntent(
                                            FavoritesIntent.FolderSelected(numericFolderId)
                                        )
                                    },
                                )
                            }
                        GlassMenuDivider()
                        GlassMenuItem(
                            text = "管理收藏夹",
                            leadingIcon = Icons.Rounded.Folder,
                            onClick = {
                                favoritesFolderMenuState.dismiss()
                                favoritesViewModel.onIntent(FavoritesIntent.FolderManagementOpened)
                            },
                        )
                    }
                }
                if (selectedTab == MainTab.Collect && canShowAuthenticatedUi) {
                    FavoritesModalHost(favoritesViewModel)
                }
            }
        }

        if (useNavigationRail) {
            // 内容占满整宽；导航按钮悬浮在左侧 overlay，不再占布局位。
            GlassCaptureHost(
                modifier = Modifier.fillMaxSize(),
                sourceContent = {
                    pagerContent(Modifier.fillMaxSize().then(
                        if (hideNavigation) Modifier else Modifier.nestedScroll(navigationVisibility)
                    ))
                },
                overlayContent = {
                    Box(modifier = Modifier.fillMaxSize()) {
                        val railMotionMs = if (motionEnabled()) 180 else 0
                        AnimatedVisibility(
                            visible = !hideNavigation && navigationVisibility.visible,
                            modifier = Modifier.align(Alignment.CenterStart),
                            enter = slideInHorizontally(tween(railMotionMs)) { -it },
                            exit = slideOutHorizontally(tween(railMotionMs)) { -it },
                        ) {
                            TabletFloatingNavigationButtons(
                                selectedTab = selectedTab,
                                onTabSelected = ::selectTab,
                                modifier = Modifier.padding(start = TabletFloatingNavDefaults.outerMargin),
                            )
                        }
                        glassChrome()
                    }
                },
            )
        } else {
            val bottomEdgeMaskHeight = if (!hideNavigation) {
                glassStyle.barHeight + glassStyle.outerMargin + 32.dp + navigationBarInset
            } else {
                0.dp
            }
            GlassCaptureHost(
                modifier = Modifier.fillMaxSize(),
                bottomEdgeMaskHeight = bottomEdgeMaskHeight,
                sourceContent = {
                    pagerContent(Modifier.fillMaxSize())
                },
                overlayContent = glassChrome,
            )
        }
    }
}

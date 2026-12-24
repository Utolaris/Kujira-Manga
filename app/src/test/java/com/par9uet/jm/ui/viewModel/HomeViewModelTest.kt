package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.ActionResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicPage
import com.par9uet.jm.data.models.ComicPageList
import com.par9uet.jm.data.models.ComicSearchOrderFilter
import com.par9uet.jm.data.models.ComicSearchPage
import com.par9uet.jm.data.models.CommentPage
import com.par9uet.jm.data.models.HomeComicSwiperItem
import com.par9uet.jm.data.models.WeekData
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.storage.ContentPreferences
import com.par9uet.jm.storage.RecommendationPreferences
import com.par9uet.jm.startup.StartupHomeLoad
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 首页分类 lazy 加载测试：
 * - 首页最终展示顺序统一交换当前第 1、2 页，并默认加载交换后的第 1 页
 * - 其它分类点击才请求，再次点击复用缓存
 * - force refresh 只刷新当前分类
 * - 推荐拓扑变化时，迟到的旧请求结果不得写入新状态
 * - 失败后可重试
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    @Test
    fun `home and related grids filter before deduplicating by id`() {
        val blocked = Comic.create(1, "blocked", emptyList(), tagList = listOf("CAT"))
        val visible = Comic.create(1, "visible", emptyList())
        val items = listOf(blocked, visible, visible)
        assertEquals(listOf(visible), visibleGridComics(items, listOf("cat")))
        assertEquals(listOf(blocked), visibleGridComics(items, emptyList()))
    }


    private val unreadStatus = object : com.par9uet.jm.notification.model.NotificationUnreadStatus {
        override val hasUnread = kotlinx.coroutines.flow.MutableStateFlow(false)
    }

    private val scheduler = TestCoroutineScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeSettings : ContentPreferences, RecommendationPreferences, com.par9uet.jm.storage.ContentLanguagePreferences, com.par9uet.jm.storage.MiscSettingsPreferences {
        constructor()

        constructor(recommendEnabled: Boolean) {
            _preferenceRecommendEnabled.value = recommendEnabled
        }

        fun setRecommendEnabled(enabled: Boolean) {
            _preferenceRecommendEnabled.value = enabled
        }

        private val _blockedTags = MutableStateFlow(emptyList<String>())
        override val blockedTags = _blockedTags.asStateFlow()
        override val blockedCommentKeywords = kotlinx.coroutines.flow.MutableStateFlow(emptyList<String>())
        private val _preferenceRecommendEnabled = MutableStateFlow(false)
        override val preferenceRecommendEnabled = _preferenceRecommendEnabled.asStateFlow()
        override val appLanguage = MutableStateFlow("CN")
        override val misc = MutableStateFlow(com.par9uet.jm.storage.MiscSettingsState())
    }

    private class FakeComicRepository(
        private val embeddedHandler: suspend (String) -> NetWorkResult<List<Comic>> =
            { NetWorkResult.Error("stub") },
        private val networkHandler: suspend () -> NetWorkResult<List<HomeComicSwiperItem>> =
            { NetWorkResult.Error("stub") },
    ) : ComicRepository {
        val embeddedCalls = mutableListOf<String>()
        var networkPageCalls = 0

        override suspend fun getEmbeddedHomeCategory(
            categoryId: String
        ): NetWorkResult<List<Comic>> {
            embeddedCalls.add(categoryId)
            return embeddedHandler(categoryId)
        }

        override suspend fun getNetworkHomePage(): NetWorkResult<List<HomeComicSwiperItem>> {
            networkPageCalls++
            return networkHandler()
        }

        override suspend fun getComicDetail(id: Int): NetWorkResult<Comic> =
            NetWorkResult.Error("stub")

        override suspend fun collectComic(id: Int): NetWorkResult<Unit> =
            NetWorkResult.Error("stub")

        override suspend fun unCollectComic(id: Int): NetWorkResult<Unit> =
            NetWorkResult.Error("stub")

        override suspend fun getComicPicList(id: Int): NetWorkResult<ComicPageList> =
            NetWorkResult.Error("stub")

        override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray? = null

        override suspend fun getComicList(
            page: Int,
            order: ComicSearchOrderFilter,
            searchContent: String,
            year: String,
            month: String,
        ): NetWorkResult<ComicSearchPage> = NetWorkResult.Error("stub")

        override suspend fun getWeekData(): NetWorkResult<WeekData> =
            NetWorkResult.Error("stub")

        override suspend fun getWeekRecommendComicList(
            page: Int,
            categoryId: String,
            typeId: String
        ): NetWorkResult<ComicPage> = NetWorkResult.Error("stub")

        override suspend fun getCommentList(
            page: Int,
            comicId: Int
        ): NetWorkResult<CommentPage> = NetWorkResult.Error("stub")

        override suspend fun comment(
            content: String,
            comicId: Int,
            commentId: Int?
        ): NetWorkResult<ActionResult> = NetWorkResult.Error("stub")

    }

    private fun item(id: Int): Comic = Comic(
        id = id,
        name = "comic$id",
        authorList = emptyList(),
        description = "",
        readCount = 0,
        likeCount = 0,
        commentCount = 0,
        tagList = emptyList(),
        roleList = emptyList(),
        workList = emptyList(),
        price = 0,
    )

    private fun page(id: String, title: String, items: List<Comic>) =
        HomeComicSwiperItem(
            id = id,
            title = title,
            list = items,
        )

    private fun embeddedOk(categoryId: String): NetWorkResult<List<Comic>> =
        NetWorkResult.Success(listOf(item(categoryId.hashCode())))

    @Test
    fun changingLanguageReloadsPromoteAndEmbeddedCaches() = runTest(scheduler) {
        val settings = FakeSettings(recommendEnabled = true)
        val repo = FakeComicRepository(
            embeddedHandler = { NetWorkResult.Success(listOf(item(9).copy(name = settings.appLanguage.value))) },
            networkHandler = {
                NetWorkResult.Success(listOf(
                    page("first", "first", listOf(item(1))),
                    page("second", "second", listOf(item(2).copy(name = settings.appLanguage.value))),
                ))
            },
        )
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.refreshHome()
        advanceUntilIdle()
        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        assertEquals("CN", vm.homeState.value.states[HomeViewModel.CATEGORY_LATEST]?.content?.single()?.name)

        settings.appLanguage.value = "TW"
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals(2, repo.networkPageCalls)
        assertEquals("TW", vm.homeState.value.states["net_second"]?.content?.single()?.name)
        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        assertEquals(2, repo.embeddedCalls.count { it == HomeViewModel.CATEGORY_LATEST })
        assertEquals("TW", vm.homeState.value.states[HomeViewModel.CATEGORY_LATEST]?.content?.single()?.name)
    }

    @Test
    fun responseFromPreviousLanguageCannotReplaceNewHome() = runTest(scheduler) {
        val settings = FakeSettings(recommendEnabled = true)
        settings.appLanguage.value = "TW"
        val oldResponse = kotlinx.coroutines.CompletableDeferred<NetWorkResult<List<HomeComicSwiperItem>>>()
        var calls = 0
        val repo = FakeComicRepository(networkHandler = {
            if (++calls == 1) oldResponse.await()
            else NetWorkResult.Success(listOf(page("new", "简体推荐", listOf(item(2)))))
        })
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.refreshHome()
        runCurrent()
        settings.appLanguage.value = "CN"
        vm.refreshHome()
        runCurrent()
        oldResponse.complete(NetWorkResult.Success(listOf(page("old", "旧语言推荐", listOf(item(1))))))
        advanceUntilIdle()
        assertEquals("net_new", vm.homeState.value.selectedCategoryId)
        assertTrue(vm.homeState.value.categories.none { it.id == "net_old" })
    }

    @Test
    fun coldStartRecommendationFailureRecoversWithoutRestartingOrChangingSelectedCategory() = runTest(scheduler) {
        var online = false
        val repo = FakeComicRepository(
            embeddedHandler = { embeddedOk(it) },
            networkHandler = {
                if (online) NetWorkResult.Success(listOf(page("rec", "推荐", listOf(item(7)))))
                else NetWorkResult.Error("网络连接失败")
            },
        )
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            assertEquals(1, repo.networkPageCalls)
            assertEquals("builtin_week_hot", vm.homeState.value.selectedCategoryId)
            assertTrue(vm.homeState.value.states["builtin_week_hot"]!!.content.isNotEmpty())

            vm.selectHomeCategory("builtin_month_hot")
            runCurrent()
            val existingContent = vm.homeState.value.states["builtin_month_hot"]!!.content
            online = true
            advanceTimeBy(2_000)
            runCurrent()

            assertEquals(2, repo.networkPageCalls)
            assertTrue(vm.homeState.value.categories.any { it.id == "net_rec" })
            assertEquals("builtin_month_hot", vm.homeState.value.selectedCategoryId)
            assertEquals(existingContent, vm.homeState.value.states["builtin_month_hot"]!!.content)
            // 恢复后只补齐栏目入口，不预取正文；点开才显示。
            assertNull(vm.homeState.value.states["net_rec"])
            vm.selectHomeCategory("net_rec")
            runCurrent()
            assertEquals(2, repo.networkPageCalls)
            assertEquals(listOf(7), vm.homeState.value.states["net_rec"]!!.content.map { it.id })
            advanceTimeBy(120_000)
            runCurrent()
            assertEquals(2, repo.networkPageCalls)
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun recommendationRetriesBackOffAndContinueAtOneMinuteWhileHomeIsActive() = runTest(scheduler) {
        val repo = FakeComicRepository(embeddedHandler = { embeddedOk(it) })
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            var expectedCalls = 1
            for (waitMs in listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L, 60_000L)) {
                advanceTimeBy(waitMs - 1)
                runCurrent()
                assertEquals(expectedCalls, repo.networkPageCalls)
                advanceTimeBy(1)
                runCurrent()
                assertEquals(++expectedCalls, repo.networkPageCalls)
            }
            assertEquals(1, repo.embeddedCalls.size)
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun leavingHomePausesRetriesAndReturningImmediatelyRecoversMissingRecommendations() = runTest(scheduler) {
        var online = false
        val repo = FakeComicRepository(
            embeddedHandler = { embeddedOk(it) },
            networkHandler = {
                if (online) NetWorkResult.Success(listOf(page("rec", "推荐", listOf(item(7)))))
                else NetWorkResult.Error("网络连接失败")
            },
        )
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            vm.setHomeActive(false)
            advanceTimeBy(120_000)
            runCurrent()
            assertEquals(1, repo.networkPageCalls)

            online = true
            vm.setHomeActive(true)
            vm.setHomeActive(true)
            runCurrent()
            assertEquals(2, repo.networkPageCalls)
            assertTrue(vm.homeState.value.categories.any { it.id == "net_rec" })
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun disablingRecommendationDiscardsAnInFlightRetryAndStopsFurtherRetries() = runTest(scheduler) {
        val gate = CompletableDeferred<NetWorkResult<List<HomeComicSwiperItem>>>()
        var first = true
        val repo = FakeComicRepository(
            embeddedHandler = { embeddedOk(it) },
            networkHandler = {
                if (first) {
                    first = false
                    NetWorkResult.Error("网络连接失败")
                } else gate.await()
            },
        )
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(2, repo.networkPageCalls)

            settings.setRecommendEnabled(false)
            vm.refreshHome()
            gate.complete(NetWorkResult.Success(listOf(page("rec", "推荐", listOf(item(7))))))
            advanceUntilIdle()

            assertEquals(2, repo.networkPageCalls)
            assertTrue(vm.homeState.value.categories.none { it.id.startsWith("net_") })
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun emptyRecommendationResponseIsNotCachedForTheWholeProcess() = runTest(scheduler) {
        var first = true
        val repo = FakeComicRepository(
            networkHandler = {
                val items = if (first) emptyList() else listOf(item(7))
                first = false
                NetWorkResult.Success(listOf(page("rec", "推荐", items)))
            },
        )
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            // 空响应按失败处理：先退回内置分类，不把空栏目缓存为进程级成功结果。
            delay(1_000)
            assertEquals(1, repo.embeddedCalls.size)
            assertTrue(vm.homeState.value.categories.none { it.id.startsWith("net_") })
            assertEquals("builtin_week_hot", vm.homeState.value.selectedCategoryId)
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun reenteringHomeRefreshesOnlyAfterFiveMinutes() = runTest(scheduler) {
        var now = 0L
        val repo = FakeComicRepository(networkHandler = {
            NetWorkResult.Success(listOf(page("rec", "推荐", listOf(item(7)))))
        })
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings, nowMillis = { now })
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            vm.setHomeActive(false)
            now = 299_999L
            vm.setHomeActive(true)
            runCurrent()
            assertEquals(1, repo.networkPageCalls)
            vm.setHomeActive(false)
            now++
            vm.setHomeActive(true)
            runCurrent()
            assertEquals(2, repo.networkPageCalls)
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun temporarilyEmptyRefreshPreservesPreviouslyLoadedRecommendationTabsAndContent() = runTest(scheduler) {
        var first = true
        val repo = FakeComicRepository(networkHandler = {
            val items = if (first) listOf(item(7)) else emptyList()
            first = false
            NetWorkResult.Success(listOf(page("rec", "推荐", items)))
        })
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)
        vm.setHomeActive(true)
        try {
            vm.refreshHome()
            runCurrent()
            vm.refreshSelectedHomeCategory()
            runCurrent()

            assertEquals(2, repo.networkPageCalls)
            assertEquals("net_rec", vm.homeState.value.selectedCategoryId)
            val retained = vm.homeState.value.states.getValue("net_rec")
            assertEquals(listOf(7), retained.content.map { it.id })
            assertFalse(retained.isLoading)
        } finally {
            vm.setHomeActive(false)
        }
    }

    @Test
    fun recommendOffStartupPromotesCurrentSecondPageToFirst() = runTest(scheduler) {
        val repo = FakeComicRepository(embeddedHandler = { embeddedOk(it) })
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()

        assertEquals(listOf("builtin_week_hot"), repo.embeddedCalls)
        assertEquals(0, repo.networkPageCalls)
        assertEquals("builtin_week_hot", vm.homeState.value.selectedCategoryId)
        assertEquals(1, vm.homeState.value.states["builtin_week_hot"]?.content?.size)
        assertEquals(
            listOf("本周热门", "最新上架"),
            vm.homeState.value.categories.take(2).map { it.title },
        )
    }

    @Test
    fun recommendOnPromotesCurrentSecondPageToFirst() = runTest(scheduler) {
        val repo = FakeComicRepository(
            embeddedHandler = { embeddedOk(it) },
            networkHandler = {
                NetWorkResult.Success(
                    listOf(
                        page("serial", "连载漫画", listOf(item(1))),
                        page("rec", "C108推荐本本", listOf(item(2))),
                        page("other", "其它栏目", listOf(item(3))),
                    )
                )
            },
        )
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()

        assertEquals(1, repo.networkPageCalls)
        assertTrue(repo.embeddedCalls.isEmpty())
        assertEquals("net_rec", vm.homeState.value.selectedCategoryId)
        assertEquals(
            listOf("C108推荐本本", "连载漫画", "其它栏目", "本周热门"),
            vm.homeState.value.categories.take(4).map { it.title },
        )
        // 首屏只加载可视栏目：其余推荐栏目只有目录，正文等点击。
        assertEquals(listOf(2), vm.homeState.value.states["net_rec"]?.content?.map { it.id })
        assertNull(vm.homeState.value.states["net_serial"])
        assertNull(vm.homeState.value.states["net_other"])
        assertNull(vm.homeState.value.states[HomeViewModel.CATEGORY_LATEST])

        vm.selectHomeCategory("net_rec")
        advanceUntilIdle()
        assertEquals(1, repo.networkPageCalls)
        assertEquals(listOf(2), vm.homeState.value.states["net_rec"]?.content?.map { it.id })

        // 点击其它推荐栏目：从已拿到的目录里取完整列表，不再发请求。
        vm.selectHomeCategory("net_other")
        advanceUntilIdle()
        assertEquals("net_other", vm.homeState.value.selectedCategoryId)
        assertEquals(1, repo.networkPageCalls)
        assertEquals(listOf(3), vm.homeState.value.states["net_other"]?.content?.map { it.id })
    }

    @Test
    fun recommendationPrefixIsDynamicAndDoesNotHardcodeC108() = runTest(scheduler) {
        val repo = FakeComicRepository(
            networkHandler = {
                NetWorkResult.Success(
                    listOf(
                        page("serial", "连载漫画", listOf(item(1))),
                        page("rec", "C109推荐本本", listOf(item(2))),
                        page("other", "其它栏目", listOf(item(3))),
                    )
                )
            },
        )
        val vm = HomeViewModel(
            repo,
            FakeSettings(recommendEnabled = true),
            FakeSettings(),
            FakeSettings(),
            unreadStatus,
            FakeSettings(),
        )

        vm.refreshHome()
        advanceUntilIdle()

        assertEquals(
            listOf("C109推荐本本", "连载漫画", "其它栏目"),
            vm.homeState.value.categories.take(3).map { it.title },
        )
        assertEquals(listOf(2), vm.homeState.value.states["net_rec"]?.content?.map { it.id })
        assertNull(vm.homeState.value.states["net_serial"])
    }

    @Test
    fun unrelatedSecondPromoteSectionAlsoBecomesFirst() = runTest(scheduler) {
        val repo = FakeComicRepository(
            networkHandler = {
                NetWorkResult.Success(
                    listOf(
                        page("first", "连载漫画", listOf(item(1))),
                        page("second", "其它栏目 A", listOf(item(2))),
                        page("third", "其它栏目 B", listOf(item(3))),
                    )
                )
            },
        )
        val vm = HomeViewModel(
            repo,
            FakeSettings(recommendEnabled = true),
            FakeSettings(),
            FakeSettings(),
            unreadStatus,
            FakeSettings(),
        )

        vm.refreshHome()
        advanceUntilIdle()

        assertEquals(
            listOf("其它栏目 A", "连载漫画", "其它栏目 B"),
            vm.homeState.value.categories.take(3).map { it.title },
        )
        assertEquals("net_second", vm.homeState.value.selectedCategoryId)
        // 首位栏目只有点开才进正文。
        assertNull(vm.homeState.value.states["net_first"])
        vm.selectHomeCategory("net_first")
        advanceUntilIdle()
        assertEquals(listOf(1), vm.homeState.value.states["net_first"]?.content?.map { it.id })
    }

    @Test
    fun clickingCategoryRequestsItOnceThenUsesCache() = runTest(scheduler) {
        val repo = FakeComicRepository(embeddedHandler = { embeddedOk(it) })
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()

        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        assertEquals(listOf("builtin_week_hot", HomeViewModel.CATEGORY_LATEST), repo.embeddedCalls)
        assertEquals(HomeViewModel.CATEGORY_LATEST, vm.homeState.value.selectedCategoryId)

        // 再次点击同一分类：无新请求。
        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        assertEquals(2, repo.embeddedCalls.size)

        // 切走再切回：命中缓存，无新请求。
        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()
        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        assertEquals(2, repo.embeddedCalls.size)
        assertEquals(1, vm.homeState.value.states[HomeViewModel.CATEGORY_LATEST]?.content?.size)
    }

    @Test
    fun forceRefreshOnlyRefreshesCurrentCategory() = runTest(scheduler) {
        val repo = FakeComicRepository(embeddedHandler = { embeddedOk(it) })
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()
        vm.selectHomeCategory(HomeViewModel.CATEGORY_LATEST)
        advanceUntilIdle()
        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()

        vm.refreshSelectedHomeCategory()
        advanceUntilIdle()

        assertEquals(
            listOf("builtin_week_hot", HomeViewModel.CATEGORY_LATEST, "builtin_week_hot"),
            repo.embeddedCalls,
        )
        // 其它分类缓存未被破坏。
        assertEquals(1, vm.homeState.value.states[HomeViewModel.CATEGORY_LATEST]?.content?.size)
    }

    @Test
    fun staleResultAfterRecommendationTopologyChangeIsDiscarded() = runTest(scheduler) {
        val gate = CompletableDeferred<NetWorkResult<List<Comic>>>()
        val repo = FakeComicRepository(
            embeddedHandler = {
                if (it == "builtin_week_hot") gate.await() else embeddedOk(it)
            },
            networkHandler = { NetWorkResult.Success(listOf(page("home", "首页", listOf(item(3))))) },
        )
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()
        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()
        assertTrue(vm.homeState.value.states["builtin_week_hot"]?.isLoading == true)

        // 用户开启网络推荐：旧请求 token 作废，首页切换到推荐 + Embedded 分类拓扑。
        settings.setRecommendEnabled(true)
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals("net_home", vm.homeState.value.selectedCategoryId)

        // 迟到的旧请求完成：不得写入任何状态。
        gate.complete(NetWorkResult.Success(listOf(item(9))))
        advanceUntilIdle()

        assertNull(vm.homeState.value.states["builtin_week_hot"])
        // 网络推荐正常展开。
        assertTrue(vm.homeState.value.categories.isNotEmpty())
        assertTrue(vm.homeState.value.states.values.any { it.content.isNotEmpty() })
    }

    @Test
    fun failedCategoryCanRetry() = runTest(scheduler) {
        var fail = true
        val repo = FakeComicRepository(
            embeddedHandler = {
                if (it == "builtin_doujin" && fail) {
                    NetWorkResult.Error("boom")
                } else {
                    embeddedOk(it)
                }
            },
        )
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()
        vm.selectHomeCategory("builtin_doujin")
        advanceUntilIdle()
        assertTrue(vm.homeState.value.states["builtin_doujin"]?.isError == true)
        assertEquals("boom", vm.homeState.value.states["builtin_doujin"]?.errorMsg)
        assertFalse(vm.homeState.value.states["builtin_doujin"]?.isLoading == true)

        // 重试成功。
        fail = false
        vm.refreshSelectedHomeCategory()
        advanceUntilIdle()
        assertFalse(vm.homeState.value.states["builtin_doujin"]?.isError == true)
        assertEquals(1, vm.homeState.value.states["builtin_doujin"]?.content?.size)
    }

    @Test
    fun networkRecommendationAddsTabsWithoutReplacingEmbeddedCategories() = runTest(scheduler) {
        val repo = FakeComicRepository(
            embeddedHandler = { embeddedOk(it) },
            networkHandler = {
                NetWorkResult.Success(
                    listOf(
                        page("serial", "连载漫画", listOf(item(1))),
                        page("rec", "C108推荐本本", listOf(item(2))),
                    )
                )
            },
        )
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        // 默认只加载交换后的 Embedded 第 1 页。
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals(1, repo.embeddedCalls.size)

        // 开启网络推荐：/promote 展开为 tab，同时保留 Embedded 分类入口。
        settings.setRecommendEnabled(true)
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals(1, repo.networkPageCalls)
        assertEquals(
            listOf("C108推荐本本", "连载漫画"),
            vm.homeState.value.categories.take(2).map { it.title },
        )
        assertTrue(vm.homeState.value.categories.any { it.id == HomeViewModel.CATEGORY_LATEST })
        assertEquals("net_rec", vm.homeState.value.selectedCategoryId)

        // 关闭网络推荐：回到 Embedded。首屏分类此前从未加载过，此时才按需请求一次。
        settings.setRecommendEnabled(false)
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals(1, repo.embeddedCalls.size)
        assertEquals("builtin_week_hot", vm.homeState.value.selectedCategoryId)
        assertTrue(vm.homeState.value.categories.none { it.id == "net_rec" })
    }

    @Test
    fun togglePreferenceWhileCategoryLoadingDoesNotBlockLaterLoad() = runTest(scheduler) {
        val gate = CompletableDeferred<NetWorkResult<List<Comic>>>()
        var firstWeekHot = true
        val repo = FakeComicRepository(
            embeddedHandler = {
                if (it == "builtin_week_hot" && firstWeekHot) {
                    firstWeekHot = false
                    gate.await()
                } else {
                    embeddedOk(it)
                }
            },
            networkHandler = {
                NetWorkResult.Success(
                    listOf(
                        page("serial", "连载漫画", listOf(item(4))),
                        page("rec", "C109推荐本本", listOf(item(5))),
                    )
                )
            },
        )
        val settings = FakeSettings()
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings)

        vm.refreshHome()
        advanceUntilIdle()
        assertTrue(vm.homeState.value.states["builtin_week_hot"]?.isLoading == true)

        // 当前默认页加载中切换推荐开关：默认分类切到交换后的 /promote 第 1 页。
        settings.setRecommendEnabled(true)
        vm.refreshHome()
        advanceUntilIdle()
        assertEquals("net_rec", vm.homeState.value.selectedCategoryId)

        // 迟到的旧默认页结果被丢弃。
        gate.complete(NetWorkResult.Success(listOf(item(9))))
        advanceUntilIdle()

        // 之后点击旧默认页必须发起新请求，不能被孤立 loading 吞掉。
        val callsBefore = repo.embeddedCalls.size
        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()
        assertEquals(callsBefore + 1, repo.embeddedCalls.size)
        assertFalse(vm.homeState.value.states["builtin_week_hot"]?.isLoading == true)
        assertEquals(1, vm.homeState.value.states["builtin_week_hot"]?.content?.size)
    }

    @Test
    fun rapidAToBToAKeepsAWithAValidRequest() = runTest(scheduler) {
        val aGate = CompletableDeferred<NetWorkResult<List<Comic>>>()
        val repo = FakeComicRepository(
            embeddedHandler = { categoryId ->
                if (categoryId == "builtin_week_hot") aGate.await() else embeddedOk(categoryId)
            },
        )
        val vm = HomeViewModel(repo, FakeSettings(), FakeSettings(), FakeSettings(), unreadStatus, FakeSettings())
        vm.refreshHome()
        advanceUntilIdle()

        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()
        vm.selectHomeCategory("builtin_month_hot")
        advanceUntilIdle()
        vm.selectHomeCategory("builtin_week_hot")
        advanceUntilIdle()

        assertEquals("builtin_week_hot", vm.homeState.value.selectedCategoryId)
        assertTrue(vm.homeState.value.states["builtin_week_hot"]?.isLoading == true)
        assertEquals(1, repo.embeddedCalls.count { it == "builtin_week_hot" })

        aGate.complete(NetWorkResult.Success(listOf(item(99))))
        advanceUntilIdle()
        assertFalse(vm.homeState.value.states["builtin_week_hot"]?.isLoading == true)
        assertEquals(listOf(99), vm.homeState.value.states["builtin_week_hot"]?.content?.map { it.id })
    }

    @Test
    fun refreshingCachedCategoryKeepsItsContentVisible() = runTest(scheduler) {
        val refreshGate = CompletableDeferred<NetWorkResult<List<Comic>>>()
        var weekHotCalls = 0
        val repo = FakeComicRepository(
            embeddedHandler = { categoryId ->
                if (categoryId == "builtin_week_hot" && ++weekHotCalls == 2) {
                    refreshGate.await()
                } else {
                    NetWorkResult.Success(listOf(item(1)))
                }
            },
        )
        val vm = HomeViewModel(repo, FakeSettings(), FakeSettings(), FakeSettings(), unreadStatus, FakeSettings())
        vm.refreshHome()
        advanceUntilIdle()

        vm.refreshSelectedHomeCategory()
        advanceUntilIdle()

        val refreshing = vm.homeState.value.states["builtin_week_hot"]
        assertTrue(refreshing?.isLoading == true)
        assertEquals(listOf(1), refreshing?.content?.map { it.id })

        refreshGate.complete(NetWorkResult.Success(listOf(item(2))))
        advanceUntilIdle()
        assertEquals(
            listOf(2),
            vm.homeState.value.states["builtin_week_hot"]?.content?.map { it.id },
        )
    }

    @Test fun startupWaitIncludesRecommendationFailureFallbackButNotLaterRefreshes() = runTest(scheduler) {
        val promote = CompletableDeferred<NetWorkResult<List<HomeComicSwiperItem>>>()
        val firstCategory = CompletableDeferred<NetWorkResult<List<Comic>>>()
        val refresh = CompletableDeferred<NetWorkResult<List<Comic>>>()
        var calls = 0
        val repo = FakeComicRepository(
            networkHandler = { promote.await() },
            embeddedHandler = { if (++calls == 1) firstCategory.await() else refresh.await() },
        )
        val startup = StartupHomeLoad()
        val settings = FakeSettings(recommendEnabled = true)
        val vm = HomeViewModel(repo, settings, settings, settings, unreadStatus, settings, startup)
        vm.refreshHome(); runCurrent()
        var ready = false
        val waiting = backgroundScope.launch { startup.awaitIdle(); ready = true }
        runCurrent()
        assertFalse(ready)
        promote.complete(NetWorkResult.Error("offline")); runCurrent()
        assertFalse(ready)
        assertEquals(1, calls)
        firstCategory.complete(NetWorkResult.Success(listOf(item(1))))
        waiting.join()
        assertTrue(ready)
        vm.refreshSelectedHomeCategory(); runCurrent()
        startup.awaitIdle()
        assertTrue(vm.homeState.value.states.values.any { it.isLoading })
        refresh.complete(NetWorkResult.Success(listOf(item(2)))); runCurrent()
    }

}

package com.par9uet.jm.favorites.presentation

import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.PagingDataPresenter
import androidx.paging.PagingDataEvent
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.TagFilterLogic
import com.par9uet.jm.favorites.TestFavoriteSession
import com.par9uet.jm.favorites.data.FavoriteDownloader
import com.par9uet.jm.favorites.data.FavoriteLocalMutation
import com.par9uet.jm.favorites.data.FavoriteMetadataPayload
import com.par9uet.jm.favorites.data.FavoriteRemoteMutation
import com.par9uet.jm.favorites.data.FavoriteRemotePage
import com.par9uet.jm.favorites.data.FavoriteRemoteQuery
import com.par9uet.jm.favorites.model.FavoriteLocalQuery
import com.par9uet.jm.favorites.model.FavoriteSyncUiState
import com.par9uet.jm.favorites.model.FavoritesFilter
import com.par9uet.jm.favorites.model.FavoritesFilterPreview
import com.par9uet.jm.favorites.model.FavoritesIntent
import com.par9uet.jm.favorites.model.FavoritesModal
import com.par9uet.jm.favorites.model.FavoritesSelectionState
import com.par9uet.jm.favorites.sync.FavoriteSyncRequestKind
import com.par9uet.jm.favorites.sync.FavoriteSyncRequester
import com.par9uet.jm.favorites.usecase.CreateFavoriteFolder
import com.par9uet.jm.favorites.usecase.DeleteFavoriteFolder
import com.par9uet.jm.favorites.usecase.DownloadSelectedFavorites
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import com.par9uet.jm.favorites.usecase.RenameFavoriteFolder
import com.par9uet.jm.favorites.usecase.UncollectFavorites
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.storage.ContentPreferences
import com.par9uet.jm.ui.models.ListPositionMemory
import com.par9uet.jm.ui.models.favoritesListPositionKey
import com.par9uet.jm.core.ToastManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesViewModelTest {
    @Test fun `clear removes tags authors and matching mode without dismissing the filter sheet`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("雨"))
        environment.viewModel.onIntent(FavoritesIntent.FilterApplied(setOf("科幻"), setOf("林间"), TagFilterLogic.NOT))
        environment.viewModel.onIntent(FavoritesIntent.FilterOpened)
        environment.viewModel.onIntent(FavoritesIntent.FilterCleared)
        val state = environment.viewModel.uiState.value
        assertEquals(FavoritesModal.Filter, state.modal)
        assertEquals(FavoritesFilter(searchText = "雨"), state.filter)
    }

    @Test fun `draft count follows local changes and scope without applying the draft`() = runTest(scheduler) {
        val query = RecordingCountQuery()
        val settings = FakeLocalSettings()
        val environment = environment(query = query, settings = settings)
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(3))
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("雨"))
        val values = mutableListOf<FavoritesFilterPreview>()
        backgroundScope.launch {
            environment.viewModel.observeFilterPreview(setOf("科幻", "日常"), setOf("作者"), TagFilterLogic.OR)
                .collect { values += it }
        }
        runCurrent()
        assertEquals(CountRequest(42, emptyList(), "雨", setOf("科幻", "日常"), setOf("作者"), 3, TagFilterLogic.OR), query.requests.last())
        assertEquals(FavoritesFilterPreview(count = 12), values.last())
        assertTrue(environment.viewModel.uiState.value.filter.selectedTags.isEmpty())
        assertTrue(environment.viewModel.uiState.value.filter.selectedAuthors.isEmpty())

        query.counts.getValue(42 to 3).value = 0
        runCurrent()
        assertEquals(FavoritesFilterPreview(count = 0), values.last())
        settings.blockedTags.value = listOf("屏蔽")
        runCurrent()
        assertEquals(listOf("屏蔽"), query.requests.last().blockedTags)

        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(9))
        runCurrent()
        query.counts.getValue(42 to 9).value = 5
        runCurrent()
        query.counts.getValue(42 to 3).value = 99
        runCurrent()
        assertEquals(9, query.requests.last().folderId)
        assertEquals("", query.requests.last().searchText)
        assertEquals(FavoritesFilterPreview(count = 5), values.last())

        environment.session.switchAccount(43)
        runCurrent()
        assertEquals(43, query.requests.last().accountId)
        environment.session.signOut()
        runCurrent()
        assertEquals(FavoritesFilterPreview(), values.last())
    }

    @Test fun `failed draft count is unavailable and later scope changes can recover`() = runTest(scheduler) {
        val query = object : FavoriteLocalQuery by EmptyFavoriteLocalQuery() {
            override fun observeMatchCount(
                accountId: Int, blockedTagList: List<String>, searchText: String,
                selectedTags: Set<String>, selectedAuthors: Set<String>, folderId: Int, tagLogic: TagFilterLogic,
            ): Flow<Int> = kotlinx.coroutines.flow.flow {
                if (folderId == 0) error("Database unavailable")
                emit(4)
            }
        }
        val environment = environment(query = query)
        runCurrent()
        val values = mutableListOf<FavoritesFilterPreview>()
        backgroundScope.launch {
            environment.viewModel.observeFilterPreview(setOf("科幻"), emptySet(), TagFilterLogic.NOT)
                .collect { values += it }
        }
        runCurrent()
        assertEquals(FavoritesFilterPreview(isLoading = true), values.first())
        assertEquals(FavoritesFilterPreview(), values.last())
        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(2))
        runCurrent()
        assertEquals(FavoritesFilterPreview(count = 4), values.last())
    }

    @Test fun `thousands of stored favorites expose only loaded cards and prefetch the next local page`() = runTest(scheduler) {
        val loads = mutableListOf<PagingSource.LoadParams<Int>>()
        val query = object : FavoriteLocalQuery by EmptyFavoriteLocalQuery() {
            override fun pagingSource(
                accountId: Int, blockedTagList: List<String>, searchText: String,
                selectedTags: Set<String>, selectedAuthors: Set<String>, folderId: Int, tagLogic: TagFilterLogic,
            ): PagingSource<Int, Comic> = object : PagingSource<Int, Comic>() {
                override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
                    loads += params
                    val start = params.key ?: 0
                    val end = (start + params.loadSize).coerceAtMost(1_000)
                    return LoadResult.Page(
                        data = (start until end).map { Comic.create(it + 1, "漫画 ${it + 1}", emptyList()) },
                        prevKey = if (start == 0) null else (start - params.loadSize).coerceAtLeast(0),
                        nextKey = end.takeIf { it < 1_000 },
                        itemsBefore = start, itemsAfter = 1_000 - end,
                    )
                }
            }
        }
        val environment = environment(query = query)
        val presenter = object : PagingDataPresenter<Comic>(mainContext = Dispatchers.Main) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<Comic>) = Unit
        }
        backgroundScope.launch { environment.viewModel.collectComicPager.collectLatest { presenter.collectFrom(it) } }
        runCurrent()
        assertEquals("Unloaded Room rows must not become heightless grid slots", 48, presenter.size)
        assertEquals(0, presenter.snapshot().placeholdersAfter)
        assertTrue(loads.all { !it.placeholdersEnabled })
        assertEquals(48, presenter[47]?.id)
        runCurrent()
        assertEquals(84, presenter.size)
        assertEquals((1..84).toList(), presenter.snapshot().items.map { it.id })
        assertEquals(2, loads.size)
    }

    @Test fun `sync progress never republishes unchanged grid or folder chrome`() = runTest(scheduler) {
        val environment = environment()
        var gridEmissions = 0
        var folderEmissions = 0
        backgroundScope.launch { environment.viewModel.gridUiState.collect { gridEmissions++ } }
        backgroundScope.launch { environment.viewModel.folderUiState.collect { folderEmissions++ } }
        runCurrent()
        val gridBaseline = gridEmissions
        val folderBaseline = folderEmissions
        assertTrue(gridBaseline > 0 && folderBaseline > 0)
        repeat(100) { completed ->
            environment.sync.publish(FavoriteSyncUiState(isSyncing = true, completed = completed, total = 100))
            runCurrent()
        }
        environment.sync.publish(FavoriteSyncUiState(hasSynced = true))
        runCurrent()
        assertEquals(gridBaseline, gridEmissions)
        assertEquals(folderBaseline, folderEmissions)
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("new search"))
        runCurrent()
        assertEquals(gridBaseline + 1, gridEmissions)
        assertEquals(folderBaseline, folderEmissions)
        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(3))
        runCurrent()
        assertEquals(gridBaseline + 2, gridEmissions)
        assertEquals(folderBaseline + 1, folderEmissions)
    }

    @Test fun `initial cache loader reacts to start and finish rather than every progress tick`() = runTest(scheduler) {
        val environment = environment()
        val loading = mutableListOf<Boolean>()
        backgroundScope.launch { environment.viewModel.gridUiState.collect { loading += it.isBuildingInitialCache } }
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(isSyncing = true, isInitialBuild = true))
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(isSyncing = true, isInitialBuild = true, completed = 20, total = 100))
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(hasSynced = true))
        runCurrent()
        assertEquals(listOf(false, true, false), loading)
    }

    @Test fun `local sync click shows live count and requires confirmation before scheduling`() = runTest(scheduler) {
        val count = MutableStateFlow<Int?>(3)
        var requests = 0
        val environment = environment(
            mode = com.par9uet.jm.favorites.localModeFor(42),
            pending = com.par9uet.jm.favorites.model.PendingFavoriteChanges { count },
            exit = com.par9uet.jm.core.model.LocalModeExitScheduler { requests++; true },
        )
        runCurrent()
        assertTrue(environment.viewModel.uiState.value.isLocalMode)
        assertEquals(3, environment.viewModel.uiState.value.pendingComicCount)
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        assertEquals(FavoritesModal.LocalSync(42), environment.viewModel.uiState.value.modal)
        assertEquals(0, requests)
        count.value = 2
        runCurrent()
        assertEquals(2, environment.viewModel.uiState.value.pendingComicCount)
        environment.viewModel.onIntent(FavoritesIntent.LocalSyncConfirmed)
        environment.viewModel.onIntent(FavoritesIntent.LocalSyncConfirmed)
        assertEquals(1, requests)
        assertNull(environment.viewModel.uiState.value.modal)
        assertTrue(environment.sync.requests.isEmpty())
    }

    @Test fun `local sync dismissal does not schedule exit and scheduling failure keeps confirmation`() = runTest(scheduler) {
        var requests = 0
        val environment = environment(
            mode = com.par9uet.jm.favorites.localModeFor(42),
            exit = com.par9uet.jm.core.model.LocalModeExitScheduler { requests++; false },
        )
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        environment.viewModel.onIntent(FavoritesIntent.ModalDismissed)
        environment.viewModel.onIntent(FavoritesIntent.LocalSyncConfirmed)
        assertEquals(0, requests)
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        environment.viewModel.onIntent(FavoritesIntent.LocalSyncConfirmed)
        assertEquals(1, requests)
        assertEquals(FavoritesModal.LocalSync(42), environment.viewModel.uiState.value.modal)
    }

    @Test fun `pending count follows the account and does not depend on folder or filters`() = runTest(scheduler) {
        val mode = com.par9uet.jm.favorites.localModeFor(42)
        val environment = environment(
            mode = mode,
            pending = com.par9uet.jm.favorites.model.PendingFavoriteChanges { flowOf(if (it == 42) 9 else 2) },
        )
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(3))
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("filter"))
        runCurrent()
        assertEquals(9, environment.viewModel.uiState.value.pendingComicCount)
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        environment.session.switchAccount(7)
        mode.switchActiveAccount(7)
        runCurrent()
        assertEquals(2, environment.viewModel.uiState.value.pendingComicCount)
        assertNull(environment.viewModel.uiState.value.modal)
    }

    @Test fun `local count may be zero or unreadable and mode exit still requires confirmation`() = runTest(scheduler) {
        val count = MutableStateFlow<Int?>(null)
        val mode = com.par9uet.jm.favorites.localModeFor(42)
        val environment = environment(mode = mode, pending = com.par9uet.jm.favorites.model.PendingFavoriteChanges { count })
        runCurrent()
        assertNull(environment.viewModel.uiState.value.pendingComicCount)
        count.value = 0
        runCurrent()
        assertEquals(0, environment.viewModel.uiState.value.pendingComicCount)
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        assertEquals(FavoritesModal.LocalSync(42), environment.viewModel.uiState.value.modal)
        mode.setLocalModeEnabled(42, false)
        runCurrent()
        assertFalse(environment.viewModel.uiState.value.isLocalMode)
        assertNull(environment.viewModel.uiState.value.modal)
    }

    @Test fun `in progress local exit blocks repeated requests`() = runTest(scheduler) {
        val gate = com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()
        val environment = environment(mode = com.par9uet.jm.favorites.localModeFor(42), operationGate = gate)
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(hasSynced = true))
        runCurrent()
        gate.beginTransition()
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        assertTrue(environment.viewModel.uiState.value.isLocalModeSyncing)
        assertFalse(environment.viewModel.uiState.value.sync.hasSynced)
        assertNull(environment.viewModel.uiState.value.modal)
        gate.endTransition()
        runCurrent()
        assertFalse(environment.viewModel.uiState.value.isLocalModeSyncing)
    }

    @Test fun `confirmation cannot sync a different account before observers catch up`() = runTest(scheduler) {
        val mode = com.par9uet.jm.favorites.FakeConnectionMode(true, 42, listOf(42, 7))
        var requests = 0
        val environment = environment(mode = mode,
            exit = com.par9uet.jm.core.model.LocalModeExitScheduler { requests++; true })
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.ManualSync)
        environment.session.switchAccount(7)
        mode.switchActiveAccount(7)
        // Intentionally confirm before the account-flow collector can dismiss the old modal.
        environment.viewModel.onIntent(FavoritesIntent.LocalSyncConfirmed)
        assertEquals(0, requests)
        assertNull(environment.viewModel.uiState.value.modal)
    }

    @Test
    fun `sync progress and completion preserve the paging generation and viewport`() = runTest(scheduler) {
        val environment = environment()
        var emissions = 0
        backgroundScope.launch {
            environment.viewModel.collectComicPager.collect { emissions++ }
        }
        runCurrent()
        // StateFlow 会先吐 initialValue；以订阅稳定后的次数为基线。
        val baselineEmissions = emissions
        // 基线必须真的非零：否则「同步状态变化不重建 pager」在订阅彻底失效时也会通过。
        assertTrue("collectComicPager 必须至少发射一次初值", baselineEmissions > 0)
        val positionKey = environment.viewModel.uiState.value.positionKey()
        environment.sync.publish(FavoriteSyncUiState(isSyncing = true))
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(isSyncing = true, completed = 20, total = 20))
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState())
        runCurrent()

        assertEquals(baselineEmissions, emissions)
        // 同步状态本身不改变数据集：位置 key 必须原样不动。
        assertEquals(positionKey, environment.viewModel.uiState.value.positionKey())
    }

    @Test
    fun `sync failure opens dialog and dismissal survives unrelated UI changes`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(errorMessage = "网络连接失败"))
        runCurrent()
        assertTrue(environment.viewModel.uiState.value.syncErrorVisible)
        environment.viewModel.onIntent(FavoritesIntent.SyncErrorDismissed)
        environment.viewModel.onIntent(FavoritesIntent.SearchEntered)
        assertFalse(environment.viewModel.uiState.value.syncErrorVisible)
        assertEquals("网络连接失败", environment.viewModel.uiState.value.sync.errorMessage)

        environment.sync.publish(FavoriteSyncUiState(isSyncing = true))
        runCurrent()
        environment.sync.publish(FavoriteSyncUiState(errorMessage = "网络连接失败"))
        runCurrent()
        assertTrue(environment.viewModel.uiState.value.syncErrorVisible)
        environment.sync.publish(FavoriteSyncUiState())
        runCurrent()
        assertFalse(environment.viewModel.uiState.value.syncErrorVisible)
    }

    @Test
    fun `dialog retry preserves force refresh and leaves another modal intact`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.FilterOpened)
        environment.sync.publish(FavoriteSyncUiState(isForceRefresh = true, errorMessage = "失败"))
        runCurrent()
        assertEquals(FavoritesModal.Filter, environment.viewModel.uiState.value.modal)
        environment.viewModel.onIntent(FavoritesIntent.SyncRetried)
        assertEquals(SyncRequest(FavoriteSyncRequestKind.FORCE, 0), environment.sync.requests.single())
        assertFalse(environment.viewModel.uiState.value.syncErrorVisible)
    }

    private lateinit var scheduler: TestCoroutineScheduler

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `entered while authenticated requests automatic sync`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.AccountStateChanged(authenticated = true))
        environment.viewModel.onIntent(FavoritesIntent.Entered)

        assertEquals(
            listOf(SyncRequest(FavoriteSyncRequestKind.AUTO, folderId = 0)),
            environment.sync.requests,
        )
    }

    @Test
    fun `repeated entered events do not request another entry sync`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.AccountStateChanged(authenticated = true))
        environment.viewModel.onIntent(FavoritesIntent.Entered)
        environment.viewModel.onIntent(FavoritesIntent.Entered)

        assertEquals(1, environment.sync.requests.size)
        assertEquals(FavoriteSyncRequestKind.AUTO, environment.sync.requests.single().kind)
    }

    @Test
    fun `login while favorites is visible requests automatic sync`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.Entered)
        environment.viewModel.onIntent(FavoritesIntent.AccountStateChanged(authenticated = true))

        assertEquals(
            listOf(SyncRequest(FavoriteSyncRequestKind.AUTO, folderId = 0)),
            environment.sync.requests,
        )
    }

    @Test
    fun `folder selection resets selection search and position key, and requests that folder`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.SearchEntered)
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("query"))
        environment.viewModel.onIntent(FavoritesIntent.ComicSelectionToggled(comicId = 11))
        val searchingKey = environment.viewModel.uiState.value.positionKey()
        environment.memory.save(searchingKey, index = 8, offset = 3)

        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(folderId = 7))

        val state = environment.viewModel.uiState.value
        assertEquals(7, state.selectedFolderId)
        assertEquals(FavoritesSelectionState(), state.selection)
        assertFalse(state.searchActive)
        assertEquals("", state.filter.searchText)
        // 换文件夹 = 换了数据集：位置 key 必须换，等于从顶部开始。
        assertTrue(state.positionKey() != searchingKey)
        assertEquals(
            listOf(SyncRequest(FavoriteSyncRequestKind.AUTO, folderId = 7)),
            environment.sync.requests,
        )
    }

    @Test
    fun `position key changes whenever the search scope changes`() = runTest(scheduler) {
        data class ScopeChange(
            val scenario: String,
            val before: List<FavoritesIntent>,
            val trigger: List<FavoritesIntent>,
            val expectedSearchText: String,
        )

        // 两个入口原来各写一遍逐字相同的四元组断言，改成一张表。
        listOf(
            ScopeChange(
                scenario = "search changed",
                before = emptyList(),
                trigger = listOf(FavoritesIntent.SearchChanged("query")),
                expectedSearchText = "query",
            ),
            ScopeChange(
                scenario = "search exited",
                before = listOf(FavoritesIntent.SearchEntered, FavoritesIntent.SearchChanged("query")),
                trigger = listOf(FavoritesIntent.SearchExited),
                expectedSearchText = "",
            ),
        ).forEach { case ->
            val environment = environment()
            runCurrent()
            case.before.forEach(environment.viewModel::onIntent)

            val keyBefore = environment.viewModel.uiState.value.positionKey()
            environment.memory.save(keyBefore, index = 4, offset = 6)

            case.trigger.forEach(environment.viewModel::onIntent)

            val state = environment.viewModel.uiState.value
            assertEquals(case.scenario, case.expectedSearchText, state.filter.searchText)
            // 搜索范围变化 = 数据集变化：key 变了，上一次的位置不会串到新列表上。
            assertTrue(case.scenario, state.positionKey() != keyBefore)
        }
    }

    @Test
    fun `left with active search clears query and resets viewport`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(folderId = 7))
        environment.viewModel.onIntent(
            FavoritesIntent.FilterApplied(
                selectedTags = setOf("tag"),
                selectedAuthors = setOf("author"),
                tagLogic = TagFilterLogic.OR,
            )
        )
        environment.viewModel.onIntent(FavoritesIntent.SearchEntered)
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("query"))
        environment.viewModel.onIntent(FavoritesIntent.ComicSelectionToggled(comicId = 11))
        environment.viewModel.onIntent(FavoritesIntent.FolderManagementOpened)
        val searchingKey = environment.viewModel.uiState.value.positionKey()
        environment.memory.save(searchingKey, index = 5, offset = 2)

        environment.viewModel.onIntent(FavoritesIntent.Left)

        val state = environment.viewModel.uiState.value
        assertEquals(7, state.selectedFolderId)
        assertEquals(
            FavoritesFilter(
                selectedTags = setOf("tag"),
                selectedAuthors = setOf("author"),
                tagLogic = TagFilterLogic.OR,
            ),
            state.filter,
        )
        assertFalse(state.searchActive)
        assertEquals(FavoritesSelectionState(), state.selection)
        assertEquals(null, state.modal)
        assertEquals("", state.filter.searchText)
        // 退出带关键词的搜索 = 数据集换了：位置 key 也换，等于从顶部开始。
        assertTrue(state.positionKey() != searchingKey)
    }

    @Test
    fun `position key is preserved when the dataset did not change`() = runTest(scheduler) {
        data class Preserve(
            val scenario: String,
            val trigger: List<FavoritesIntent>,
        )

        listOf(
            Preserve(
                scenario = "left without active search",
                trigger = listOf(FavoritesIntent.Left),
            ),
            Preserve(
                scenario = "entering and exiting an empty search",
                trigger = listOf(FavoritesIntent.SearchEntered, FavoritesIntent.SearchExited),
            ),
        ).forEach { case ->
            val environment = environment()
            runCurrent()

            val savedKey = environment.viewModel.uiState.value.positionKey()

            case.trigger.forEach(environment.viewModel::onIntent)

            val state = environment.viewModel.uiState.value
            assertFalse(case.scenario, state.searchActive)
            assertEquals(case.scenario, FavoritesSelectionState(), state.selection)
            assertEquals(case.scenario, null, state.modal)
            // 数据集没换 → key 不变 → 之前存的位置照样能命中。
            assertEquals(case.scenario, savedKey, state.positionKey())
        }
    }

    @Test
    fun `repeating the same search query keeps the position key`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("query"))
        val key = environment.viewModel.uiState.value.positionKey()
        environment.memory.save(key, index = 30, offset = 3)

        // updateSearch 在 query 未变时提前返回：重复下发同一关键词不得换 key（= 不得打回顶部）。
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("query"))

        val state = environment.viewModel.uiState.value
        assertEquals(key, state.positionKey())
        assertEquals(30, environment.memory.position(key)?.index)
        assertEquals(3, environment.memory.position(key)?.offset)
    }

    @Test
    fun `account change resets account specific state`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(folderId = 7))
        environment.viewModel.onIntent(
            FavoritesIntent.FilterApplied(
                selectedTags = setOf("tag"),
                selectedAuthors = setOf("author"),
                tagLogic = TagFilterLogic.NOT,
            )
        )
        environment.viewModel.onIntent(FavoritesIntent.SearchEntered)
        environment.viewModel.onIntent(FavoritesIntent.SearchChanged("query"))
        environment.viewModel.onIntent(FavoritesIntent.ComicSelectionToggled(comicId = 11))
        environment.viewModel.onIntent(FavoritesIntent.FolderManagementOpened)
        // 位置改由全局记录维护：把当前列表的位置存下来，换号后必须一起作废。
        val savedPositionKey = favoritesListPositionKey(
            folderId = 7,
            searchText = "query",
            tags = setOf("tag"),
            authors = setOf("author"),
            tagLogic = TagFilterLogic.NOT.name,
        )
        environment.memory.save(savedPositionKey, index = 12, offset = 34)

        environment.session.switchAccount(8)
        runCurrent()

        val state = environment.viewModel.uiState.value
        assertEquals(0, state.selectedFolderId)
        assertEquals(FavoritesFilter(), state.filter)
        assertEquals(FavoritesSelectionState(), state.selection)
        assertFalse(state.searchActive)
        assertEquals(null, state.modal)
        assertNull("换号后收藏夹的保存位置必须一起作废", environment.memory.position(savedPositionKey))
    }

    @Test
    fun `move confirmed uses MoveFavorites without directly requesting sync`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.ComicSelectionToggled(comicId = 11))
        environment.viewModel.onIntent(FavoritesIntent.MoveSelected)
        assertEquals(FavoritesModal.Move, environment.viewModel.uiState.value.modal)

        environment.viewModel.onIntent(FavoritesIntent.MoveConfirmed(folderId = 7))
        advanceUntilIdle()

        assertEquals(listOf(11), environment.remote.movedIds)
        assertEquals(listOf(Triple(42, 11, 7)), environment.local.movedFavorites)
        assertTrue(environment.sync.requests.isEmpty())
        assertEquals(FavoritesSelectionState(), environment.viewModel.uiState.value.selection)
        assertEquals(null, environment.viewModel.uiState.value.modal)
    }

    @Test
    fun `folder creation refreshes the visible list without waiting for automatic sync`() = runTest(scheduler) {
        val environment = environment(remoteFolders = { mapOf(0 to "全部", 3 to "Existing", 7 to "New") })
        environment.local.cacheFolder(42, 3, "Existing")
        environment.events.clear()
        runCurrent()

        environment.viewModel.onIntent(FavoritesIntent.FolderManagementOpened)
        environment.viewModel.onIntent(FavoritesIntent.CreateFolderOpened)
        assertEquals(FavoritesModal.CreateFolder, environment.viewModel.uiState.value.modal)
        environment.viewModel.onIntent(FavoritesIntent.CreateFolderSubmitted(" New "))
        advanceUntilIdle()

        assertEquals(FavoritesModal.FolderManagement, environment.viewModel.uiState.value.modal)
        assertEquals(
            listOf("remote:create:New", "remote:folders:0:1", "local:cache-folder:42:7:New"),
            environment.events,
        )
        assertEquals(mapOf("3" to "Existing", "7" to "New"), environment.viewModel.uiState.value.folders)
        assertTrue(environment.sync.requests.isEmpty())
    }

    @Test
    fun `failed folder refresh does not replay a successful creation or claim the list is up to date`() = runTest(scheduler) {
        val environment = environment(remoteFolders = { throw java.io.IOException("offline") })
        val messages = mutableListOf<String>()
        backgroundScope.launch { environment.toastManager.message.collect { messages += it } }
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.CreateFolderSubmitted("New"))
        advanceUntilIdle()

        assertEquals(listOf("remote:create:New", "remote:folders:0:1"), environment.events)
        assertEquals(listOf("收藏夹已创建，列表暂未更新；请关闭弹窗后下拉刷新"), messages)
        assertTrue(environment.viewModel.uiState.value.folders.isEmpty())
    }

    @Test
    fun `rejected creation reports the error without refreshing folders`() = runTest(scheduler) {
        val environment = environment()
        environment.remote.createResult = NetWorkResult.Error("收藏夹名称重复")
        val messages = mutableListOf<String>()
        backgroundScope.launch { environment.toastManager.message.collect { messages += it } }
        runCurrent()
        environment.viewModel.onIntent(FavoritesIntent.CreateFolderSubmitted("New"))
        advanceUntilIdle()

        assertEquals(listOf("remote:create:New"), environment.events)
        assertEquals(listOf("收藏夹名称重复"), messages)
    }

    @Test
    fun `folder rename and deletion keep their existing local update and sync sequence`() = runTest(scheduler) {
        val environment = environment()
        runCurrent()
        environment.viewModel.onIntent(
            FavoritesIntent.RenameFolderOpened(folderId = 7, folderName = "Old")
        )
        assertEquals(
            FavoritesModal.RenameFolder(7, "Old"),
            environment.viewModel.uiState.value.modal,
        )
        environment.viewModel.onIntent(FavoritesIntent.RenameFolderSubmitted(7, " Renamed "))
        advanceUntilIdle()

        assertEquals(FavoritesModal.FolderManagement, environment.viewModel.uiState.value.modal)
        assertEquals(
            listOf("remote:rename:7:Renamed", "local:rename:42:7:Renamed", "sync:AUTO:0"),
            environment.events,
        )

        environment.events.clear()
        environment.sync.requests.clear()
        environment.viewModel.onIntent(FavoritesIntent.FolderSelected(folderId = 7))
        environment.events.clear()
        environment.sync.requests.clear()
        environment.viewModel.onIntent(
            FavoritesIntent.DeleteFolderOpened(folderId = 7, folderName = "Renamed")
        )
        assertEquals(
            FavoritesModal.DeleteFolder(7, "Renamed"),
            environment.viewModel.uiState.value.modal,
        )
        environment.viewModel.onIntent(FavoritesIntent.DeleteFolderConfirmed)
        advanceUntilIdle()

        assertEquals(FavoritesModal.FolderManagement, environment.viewModel.uiState.value.modal)
        assertEquals(0, environment.viewModel.uiState.value.selectedFolderId)
        assertEquals(
            listOf("remote:delete:7", "local:remove-folder:42:7", "sync:AUTO:0"),
            environment.events,
        )
    }

    // 原先这里有一条 `stale session cannot commit a successful move to local favorites`：
    // 它假设「远程调用成功、本地提交尚未发生」的窗口里能插入一次会话转换。真实实现里
    // 本地提交（withCurrentSession）**也在 withBoundRemoteSession 的会话锁内部**，
    // 转换必须排队到整批结束，所以这个交错不可能发生——该用例靠弱替身（bound 退化成
    // current）才成立。真正的契约「批次进行中的会话转换被推迟、批次完整跑在旧账号上」
    // 已在 FavoriteUseCasesTest 覆盖；批次内 `committed == null` 分支属防御性死代码。

    /**
     * 收藏夹的滚动位置 key：由「文件夹 + 有效筛选条件」推出。
     * key 变了 = 数据集换了 = 应该从顶部开始；没变 = 之前存的位置照样命中。
     */
    private fun com.par9uet.jm.favorites.model.FavoritesUiState.positionKey(): String =
        favoritesListPositionKey(
            folderId = selectedFolderId,
            searchText = filter.searchText,
            tags = filter.selectedTags,
            authors = filter.selectedAuthors,
            tagLogic = filter.tagLogic.name,
        )

    private data class SyncRequest(
        val kind: FavoriteSyncRequestKind,
        val folderId: Int,
    )

    private data class TestEnvironment(
        val viewModel: FavoritesViewModel,
        val session: TestFavoriteSession,
        val remote: RecordingRemoteMutation,
        val local: RecordingLocalMutation,
        val sync: RecordingSyncRequester,
        val events: MutableList<String>,
        val memory: ListPositionMemory,
        val toastManager: ToastManager,
    )

    private fun environment(
        mode: com.par9uet.jm.core.model.ConnectionModeStatus = com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(),
        pending: com.par9uet.jm.favorites.model.PendingFavoriteChanges = com.par9uet.jm.favorites.model.PendingFavoriteChanges { flowOf(0) },
        exit: com.par9uet.jm.core.model.LocalModeExitScheduler = com.par9uet.jm.core.model.LocalModeExitScheduler { true },
        operationGate: com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate = com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate(),
        query: FavoriteLocalQuery? = null,
        settings: ContentPreferences = FakeLocalSettings(),
        remoteFolders: suspend () -> Map<Int, String> = { emptyMap() },
    ): TestEnvironment {
        val events = mutableListOf<String>()
        val session = TestFavoriteSession(accountId = 42)
        val remote = RecordingRemoteMutation(events)
        val local = RecordingLocalMutation(events)
        val sync = RecordingSyncRequester(events)
        val memory = ListPositionMemory()
        val toastManager = ToastManager()
        val localQuery = query ?: object : FavoriteLocalQuery by EmptyFavoriteLocalQuery() {
            override fun observeFolders(accountId: Int) = local.folders
            override suspend fun getCachedFolders(accountId: Int) = local.folders.value
        }
        val remoteQuery = object : FavoriteRemoteQuery {
            override suspend fun getFavorites(folderId: Int, page: Int): FavoriteRemotePage {
                events += "remote:folders:$folderId:$page"
                return FavoriteRemotePage(emptyList(), remoteFolders(), totalItems = 0, totalPages = 1)
            }

            override suspend fun getMetadata(albumId: Int): FavoriteMetadataPayload = error("Unexpected metadata fetch")
        }
        val viewModel = FavoritesViewModel(
            favoriteSession = session,
            contentPreferences = settings,
            localQuery = localQuery,
            toastManager = toastManager,
            uncollectFavorites = UncollectFavorites(remote, local, session, com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(), com.par9uet.jm.favorites.inMemoryLocalChanges(), com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()),
            moveFavorites = MoveFavorites(remote, local, session, com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(), com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()),
            createFavoriteFolder = CreateFavoriteFolder(remote, session, com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(), com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()),
            deleteFavoriteFolder = DeleteFavoriteFolder(remote, local, session, com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(), com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()),
            renameFavoriteFolder = RenameFavoriteFolder(remote, local, session, com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(), com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate()),
            localFavoriteOperationGate = operationGate,
            downloadSelectedFavorites = DownloadSelectedFavorites(localQuery, NoOpFavoriteDownloader()),
            syncController = sync,
            localMode = mode,
            localModeExitScheduler = exit,
            listPositionMemory = memory,
            pendingChanges = pending,
            loadFavoriteFolderChoices = LoadFavoriteFolderChoices(localQuery, remoteQuery, session, local),
        )
        return TestEnvironment(viewModel, session, remote, local, sync, events, memory, toastManager)
    }

    private class FakeLocalSettings : ContentPreferences {
        override val blockedTags = MutableStateFlow(emptyList<String>())
        override val blockedCommentKeywords = kotlinx.coroutines.flow.MutableStateFlow(emptyList<String>())
    }

    private class RecordingSyncRequester(
        private val events: MutableList<String>,
    ) : FavoriteSyncRequester {
        private val _state = MutableStateFlow(FavoriteSyncUiState())
        override val state: StateFlow<FavoriteSyncUiState> = _state.asStateFlow()
        val requests = mutableListOf<SyncRequest>()

        fun publish(state: FavoriteSyncUiState) { _state.value = state }

        override fun request(kind: FavoriteSyncRequestKind, folderId: Int) {
            requests += SyncRequest(kind, folderId)
            events += "sync:$kind:$folderId"
        }

        override suspend fun initializeForLogin() = Unit
    }

    private class RecordingRemoteMutation(
        private val events: MutableList<String>,
    ) : FavoriteRemoteMutation {
        val movedIds = mutableListOf<Int>()
        val moveStarted = CompletableDeferred<Unit>()
        var createResult: NetWorkResult<Unit> = NetWorkResult.Success(Unit)
        var moveHandler: suspend (Int, Int) -> NetWorkResult<Unit> = { _, _ ->
            NetWorkResult.Success(Unit)
        }

        override suspend fun collectComic(comicId: Int): NetWorkResult<Unit> =
            NetWorkResult.Success(Unit)

        override suspend fun uncollectComic(comicId: Int): NetWorkResult<Unit> =
            NetWorkResult.Success(Unit)

        override suspend fun createFolder(name: String): NetWorkResult<Unit> {
            events += "remote:create:$name"
            return createResult
        }

        override suspend fun deleteFolder(folderId: Int): NetWorkResult<Unit> {
            events += "remote:delete:$folderId"
            return NetWorkResult.Success(Unit)
        }

        override suspend fun renameFolder(folderId: Int, name: String): NetWorkResult<Unit> {
            events += "remote:rename:$folderId:$name"
            return NetWorkResult.Success(Unit)
        }

        override suspend fun moveComicToFolder(comicId: Int, folderId: Int): NetWorkResult<Unit> {
            movedIds += comicId
            events += "remote:move:$comicId:$folderId"
            return moveHandler(comicId, folderId)
        }
    }

    private class RecordingLocalMutation(
        private val events: MutableList<String>,
    ) : FavoriteLocalMutation {
        val movedFavorites = mutableListOf<Triple<Int, Int, Int>>()
        val folders = MutableStateFlow<Map<String, String>>(emptyMap())

        override suspend fun addFromComic(accountId: Int, comic: Comic, folderId: Int) = Unit

        override suspend fun remove(accountId: Int, albumIds: Collection<Int>) = Unit

        override suspend fun moveToFolder(accountId: Int, albumId: Int, folderId: Int) {
            movedFavorites += Triple(accountId, albumId, folderId)
            events += "local:move:$accountId:$albumId:$folderId"
        }

        override suspend fun cacheFolder(accountId: Int, folderId: Int, name: String) {
            if (folders.value[folderId.toString()] == name) return
            folders.value = folders.value + (folderId.toString() to name)
            events += "local:cache-folder:$accountId:$folderId:$name"
        }

        override suspend fun removeFolder(accountId: Int, folderId: Int) {
            events += "local:remove-folder:$accountId:$folderId"
        }

        override suspend fun renameFolder(accountId: Int, folderId: Int, name: String) {
            events += "local:rename:$accountId:$folderId:$name"
        }
    }

    private class NoOpFavoriteDownloader : FavoriteDownloader {
        override fun downloadComics(comics: List<Comic>) = Unit
    }

    private class EmptyFavoriteLocalQuery : FavoriteLocalQuery {
        override fun observeMatchCount(
            accountId: Int, blockedTagList: List<String>, searchText: String,
            selectedTags: Set<String>, selectedAuthors: Set<String>, folderId: Int, tagLogic: TagFilterLogic,
        ): Flow<Int> = flowOf(0)

        override fun pagingSource(
            accountId: Int,
            blockedTagList: List<String>,
            searchText: String,
            selectedTags: Set<String>,
            selectedAuthors: Set<String>,
            folderId: Int,
            tagLogic: TagFilterLogic,
        ): PagingSource<Int, Comic> = EmptyPagingSource()

        override fun observeFolders(accountId: Int): Flow<Map<String, String>> =
            flowOf(emptyMap())

        override fun observeIsFavorite(accountId: Int, albumId: Int): Flow<Boolean> =
            flowOf(false)

        override fun observeTagCounts(accountId: Int, folderId: Int): Flow<Map<String, Int>> =
            flowOf(emptyMap())

        override fun observeAuthorCounts(accountId: Int, folderId: Int): Flow<Map<String, Int>> =
            flowOf(emptyMap())

        override suspend fun getCachedFolders(accountId: Int): Map<String, String> = emptyMap()

        override suspend fun getComics(accountId: Int, albumIds: Collection<Int>): List<Comic> =
            emptyList()

    }

    private data class CountRequest(
        val accountId: Int, val blockedTags: List<String>, val searchText: String,
        val tags: Set<String>, val authors: Set<String>, val folderId: Int, val logic: TagFilterLogic,
    )

    private class RecordingCountQuery : FavoriteLocalQuery by EmptyFavoriteLocalQuery() {
        val requests = mutableListOf<CountRequest>()
        val counts = mutableMapOf<Pair<Int, Int>, MutableStateFlow<Int>>()
        override fun observeMatchCount(
            accountId: Int, blockedTagList: List<String>, searchText: String,
            selectedTags: Set<String>, selectedAuthors: Set<String>, folderId: Int, tagLogic: TagFilterLogic,
        ): Flow<Int> {
            requests += CountRequest(accountId, blockedTagList, searchText, selectedTags, selectedAuthors, folderId, tagLogic)
            return counts.getOrPut(accountId to folderId) { MutableStateFlow(12) }
        }
    }

    private class EmptyPagingSource : PagingSource<Int, Comic>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> =
            LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

        override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
    }
}

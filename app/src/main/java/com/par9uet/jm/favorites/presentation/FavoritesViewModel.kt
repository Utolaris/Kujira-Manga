package com.par9uet.jm.favorites.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import com.par9uet.jm.data.models.Comic
import java.util.concurrent.atomic.AtomicInteger
import com.par9uet.jm.data.models.TagFilterLogic
import com.par9uet.jm.favorites.model.FavoriteLocalQuery
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.model.PendingFavoriteChanges
import com.par9uet.jm.favorites.model.FavoritesFilter
import com.par9uet.jm.favorites.model.FavoritesFilterPreview
import com.par9uet.jm.favorites.model.FavoritesFolderUiState
import com.par9uet.jm.favorites.model.FavoritesGridUiState
import com.par9uet.jm.favorites.model.FavoritesIntent
import com.par9uet.jm.favorites.model.FavoritesModal
import com.par9uet.jm.favorites.model.FavoritesSelectionState
import com.par9uet.jm.favorites.model.FavoritesUiState
import com.par9uet.jm.favorites.sync.FavoriteSyncRequestKind
import com.par9uet.jm.favorites.sync.FavoriteSyncRequester
import com.par9uet.jm.favorites.sync.FavoriteVisibilityPolicy
import com.par9uet.jm.favorites.usecase.CreateFavoriteFolder
import com.par9uet.jm.favorites.usecase.DeleteFavoriteFolder
import com.par9uet.jm.favorites.usecase.DownloadSelectedFavorites
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import com.par9uet.jm.favorites.usecase.RenameFavoriteFolder
import com.par9uet.jm.favorites.usecase.UncollectFavorites
import com.par9uet.jm.storage.ContentPreferences
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.NetWorkResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.par9uet.jm.core.AppHaptics
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.core.model.LocalModeExitScheduler
import com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate

private data class FavoritesPagerKey(
    val accountId: Int,
    val blockedTagList: List<String>,
    val filter: FavoritesFilter,
    val folderId: Int,
)

@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesViewModel(
    private val favoriteSession: FavoriteSession,
    private val contentPreferences: ContentPreferences,
    private val localQuery: FavoriteLocalQuery,
    private val toastManager: ToastManager,
    private val uncollectFavorites: UncollectFavorites,
    private val moveFavorites: MoveFavorites,
    private val createFavoriteFolder: CreateFavoriteFolder,
    private val deleteFavoriteFolder: DeleteFavoriteFolder,
    private val renameFavoriteFolder: RenameFavoriteFolder,
    private val downloadSelectedFavorites: DownloadSelectedFavorites,
    private val syncController: FavoriteSyncRequester,
    private val localMode: ConnectionModeStatus,
    private val localModeExitScheduler: LocalModeExitScheduler,
    private val localFavoriteOperationGate: LocalFavoriteOperationGate,
    private val listPositionMemory: com.par9uet.jm.ui.models.ListPositionMemory,
    private val pendingChanges: PendingFavoriteChanges,
    private val loadFavoriteFolderChoices: LoadFavoriteFolderChoices,
) : ViewModel() {
    private val _uiState = MutableStateFlow(FavoritesUiState())
    val uiState = _uiState.asStateFlow()
    val folderUiState = _uiState.map {
        FavoritesFolderUiState(it.selectedFolderId, it.folders)
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoritesFolderUiState())
    val gridUiState = _uiState.map {
        FavoritesGridUiState(
            selectedFolderId = it.selectedFolderId,
            filter = it.filter,
            selection = it.selection,
            searchActive = it.searchActive,
            isBuildingInitialCache = it.sync.isSyncing && it.sync.isInitialBuild,
        )
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoritesGridUiState())

    private val visibilityPolicy = FavoriteVisibilityPolicy()
    private val accountIdFlow = favoriteSession.accountIdFlow
    private val selectedFolderIdFlow = _uiState
        .map { it.selectedFolderId }
        .distinctUntilChanged()

    private val folderFlow = accountIdFlow.flatMapLatest { accountId ->
        if (accountId > 0) localQuery.observeFolders(accountId) else flowOf(emptyMap())
    }
    private val tagCountFlow = favoriteTermCountFlow { accountId, folderId ->
        localQuery.observeTagCounts(accountId, folderId)
    }
    private val authorCountFlow = favoriteTermCountFlow { accountId, folderId ->
        localQuery.observeAuthorCounts(accountId, folderId)
    }

    init {
        viewModelScope.launch {
            accountIdFlow.distinctUntilChanged().collect {
                // 账号（或会话代际）变化：所有文件夹的保存位置一起作废，
                // 新的列表从顶部开始——位置本身由全局记录维护。
                listPositionMemory.clearPrefix("${com.par9uet.jm.ui.models.ListPositionKeyFavorites}|")
                _uiState.update { state ->
                    state.copy(
                        selectedFolderId = 0,
                        selection = FavoritesSelectionState(),
                        searchActive = false,
                        filter = FavoritesFilter(),
                        modal = null,
                        syncErrorVisible = false,
                        pendingComicCount = null,
                        isLocalMode = localMode.isLocalMode,
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(folderFlow, tagCountFlow, authorCountFlow) { folders, tags, authors ->
                Triple(folders, tags, authors)
            }.collect { (folders, tags, authors) ->
                _uiState.update {
                    it.copy(
                        folders = folders,
                        tagCounts = tags,
                        authorCounts = authors,
                    )
                }
            }
        }
        viewModelScope.launch {
            syncController.state.collect { sync ->
                _uiState.update { it.copy(sync = sync, syncErrorVisible = sync.errorMessage != null) }
            }
        }
        viewModelScope.launch {
            val counts = accountIdFlow.distinctUntilChanged().flatMapLatest { accountId ->
                pendingChanges.observeCount(accountId).map { accountId to it }
            }
            combine(counts, localMode.isLocalModeFlow, localFavoriteOperationGate.isTransitioning) { count, local, busy ->
                Triple(count, local, busy)
            }.collect { (count, local, busy) ->
                if (count.first != currentAccountId()) return@collect
                _uiState.update {
                    it.copy(
                        isLocalMode = local,
                        pendingComicCount = count.second,
                        isLocalModeSyncing = busy,
                        sync = if (busy && !it.isLocalModeSyncing) it.sync.copy(hasSynced = false) else it.sync,
                        modal = if (!local && it.modal is FavoritesModal.LocalSync) null else it.modal,
                    )
                }
            }
        }
    }

    private fun favoriteTermCountFlow(
        observe: (accountId: Int, folderId: Int) -> Flow<Map<String, Int>>,
    ): Flow<Map<String, Int>> = combine(accountIdFlow, selectedFolderIdFlow) { accountId, folderId ->
        accountId to folderId
    }.flatMapLatest { (accountId, folderId) ->
        if (accountId > 0) observe(accountId, folderId) else flowOf(emptyMap())
    }

    /** Observe only while the sheet collects; draft edits never change the applied pager. */
    fun observeFilterPreview(
        selectedTags: Set<String>,
        selectedAuthors: Set<String>,
        tagLogic: TagFilterLogic,
    ): Flow<FavoritesFilterPreview> = combine(
        contentPreferences.blockedTags,
        _uiState.map { it.selectedFolderId to it.filter.searchText }.distinctUntilChanged(),
        accountIdFlow,
    ) { blockedTags, (folderId, searchText), accountId ->
        FavoritesPagerKey(
            accountId, blockedTags,
            FavoritesFilter(searchText, selectedTags, selectedAuthors, tagLogic), folderId,
        )
    }.flatMapLatest { key ->
        if (key.accountId <= 0) flowOf(FavoritesFilterPreview())
        else localQuery.observeMatchCount(
            accountId = key.accountId,
            blockedTagList = key.blockedTagList,
            searchText = key.filter.searchText,
            selectedTags = key.filter.selectedTags,
            selectedAuthors = key.filter.selectedAuthors,
            folderId = key.folderId,
            tagLogic = key.filter.tagLogic,
        ).map { FavoritesFilterPreview(count = it) }
            .onStart { emit(FavoritesFilterPreview(isLoading = true)) }
            .catch { emit(FavoritesFilterPreview()) }
    }

    /**
     * `cachedIn` 留在 `flatMapLatest` 内：换文件夹/筛选只缓存单 key 的 PagingData，
     * 避免外层 cachedIn 在 key 切换时把上一代列表混进新结果。
     * 外层 `stateIn(Eagerly)` 挂在 viewModelScope：进详情后 UI 取消收集仍保留缓存。
     */
    val collectComicPager = combine(
        contentPreferences.blockedTags,
        _uiState.map { it.selectedFolderId to it.filter }.distinctUntilChanged(),
        accountIdFlow,
    ) { blockedTagList, (folderId, filter), accountId ->
        FavoritesPagerKey(
            accountId = accountId,
            blockedTagList = blockedTagList,
            filter = filter,
            folderId = folderId,
        )
    }.flatMapLatest { key ->
        val refreshLoadSizeHint = AtomicInteger(0)
        Pager(
            // The grid renders real cards only. Room's counted null placeholders would have
            // no card height, then grow during the fling as each local page arrives.
            // 48 initial items cover a full 6-column viewport in one local SQLite query.
            config = PagingConfig(pageSize = 36, prefetchDistance = 18, initialLoadSize = 48, enablePlaceholders = false),
            pagingSourceFactory = {
                ScrollPreservingPagingSource(
                    delegate = localQuery.pagingSource(
                        accountId = key.accountId,
                        blockedTagList = key.blockedTagList,
                        searchText = key.filter.searchText,
                        selectedTags = key.filter.selectedTags,
                        selectedAuthors = key.filter.selectedAuthors,
                        folderId = key.folderId,
                        tagLogic = key.filter.tagLogic,
                    ),
                    refreshLoadSizeHint = refreshLoadSizeHint,
                )
            },
        ).flow.cachedIn(viewModelScope)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = androidx.paging.PagingData.empty(),
    )

    fun onIntent(intent: FavoritesIntent) {
        if (localFavoriteOperationGate.isTransitioning() && when (intent) {
                FavoritesIntent.ManualSync, FavoritesIntent.ForceRefresh, FavoritesIntent.SyncRetried,
                FavoritesIntent.MoveSelected, FavoritesIntent.UncollectSelected,
                is FavoritesIntent.MoveConfirmed, FavoritesIntent.UncollectConfirmed,
                FavoritesIntent.FolderManagementOpened, FavoritesIntent.CreateFolderOpened,
                is FavoritesIntent.RenameFolderOpened, is FavoritesIntent.DeleteFolderOpened,
                is FavoritesIntent.CreateFolderSubmitted, is FavoritesIntent.RenameFolderSubmitted,
                FavoritesIntent.DeleteFolderConfirmed -> true
                else -> false
            }
        ) {
            toastManager.showAsync("收藏同步期间暂不可修改收藏夹")
            return
        }
        when (intent) {
            FavoritesIntent.Entered -> {
                if (visibilityPolicy.onVisibilityChanged(true)) requestAutomaticSync()
            }
            FavoritesIntent.Left -> {
                visibilityPolicy.onVisibilityChanged(false)
                clearTransientState()
            }
            is FavoritesIntent.AccountStateChanged -> {
                if (visibilityPolicy.onAuthenticationChanged(intent.authenticated)) {
                    requestAutomaticSync()
                }
            }
            FavoritesIntent.ManualSync -> {
                if (localFavoriteOperationGate.isTransitioning()) return
                if (localMode.isLocalMode) {
                    _uiState.update { it.copy(modal = FavoritesModal.LocalSync(currentAccountId())) }
                } else {
                    viewModelScope.launch {
                        if (allowNetworkFeature()) syncController.request(
                            kind = FavoriteSyncRequestKind.MANUAL,
                            folderId = _uiState.value.selectedFolderId,
                        )
                    }
                }
            }
            FavoritesIntent.LocalSyncConfirmed -> {
                val modal = _uiState.value.modal as? FavoritesModal.LocalSync ?: return
                if (modal.accountId != currentAccountId() || !localMode.isLocalMode || localFavoriteOperationGate.isTransitioning()) {
                    dismissModal()
                } else if (localModeExitScheduler.request()) {
                    dismissModal()
                } else {
                    toastManager.showAsync("无法启动收藏同步，请重试")
                }
            }
            FavoritesIntent.ForceRefresh -> if (allowNetworkFeature()) syncController.request(FavoriteSyncRequestKind.FORCE)
            FavoritesIntent.SyncErrorDismissed -> _uiState.update { it.copy(syncErrorVisible = false) }
            FavoritesIntent.SyncRetried -> {
                if (!allowNetworkFeature()) return
                val force = _uiState.value.sync.isForceRefresh
                _uiState.update { it.copy(syncErrorVisible = false) }
                syncController.request(
                    kind = if (force) FavoriteSyncRequestKind.FORCE else FavoriteSyncRequestKind.MANUAL,
                    folderId = _uiState.value.selectedFolderId,
                )
            }

            is FavoritesIntent.FolderSelected -> selectFolder(intent.folderId)
            FavoritesIntent.SearchEntered -> _uiState.update { it.copy(searchActive = true) }
            FavoritesIntent.SearchExited -> exitSearch()
            is FavoritesIntent.SearchChanged -> updateSearch(intent.query)
            FavoritesIntent.FilterOpened -> _uiState.update {
                it.copy(modal = reduceFavoritesModal(it.modal, FavoritesIntent.FilterOpened))
            }
            is FavoritesIntent.FilterApplied -> applyFilter(intent)
            FavoritesIntent.FilterCleared -> {
                _uiState.update {
                    it.copy(
                        filter = it.filter.copy(
                            selectedTags = emptySet(),
                            selectedAuthors = emptySet(),
                            tagLogic = TagFilterLogic.AND,
                        ),
                        modal = reduceFavoritesModal(it.modal, FavoritesIntent.FilterCleared),
                    )
                }
            }
            FavoritesIntent.FilterDismissed -> transitionModal(FavoritesIntent.FilterDismissed)

            is FavoritesIntent.ComicLongPressed -> longPressComic(intent.comicId)
            is FavoritesIntent.ComicSelectionToggled -> toggleSelected(intent.comicId)
            FavoritesIntent.SelectionCleared -> clearSelection()
            FavoritesIntent.DownloadSelected -> downloadSelected()
            FavoritesIntent.MoveSelected -> if (allowNetworkFeature()) transitionModal(FavoritesIntent.MoveSelected)
            FavoritesIntent.UncollectSelected -> transitionModal(FavoritesIntent.UncollectSelected)
            is FavoritesIntent.MoveConfirmed -> moveSelected(intent.folderId)
            FavoritesIntent.UncollectConfirmed -> uncollectSelected()
            FavoritesIntent.ModalDismissed -> transitionModal(FavoritesIntent.ModalDismissed)

            FavoritesIntent.FolderManagementOpened -> if (allowNetworkFeature()) transitionModal(FavoritesIntent.FolderManagementOpened)
            FavoritesIntent.FolderManagementDismissed -> transitionModal(FavoritesIntent.FolderManagementDismissed)
            FavoritesIntent.CreateFolderOpened -> transitionModal(FavoritesIntent.CreateFolderOpened)
            is FavoritesIntent.RenameFolderOpened -> transitionModal(intent)
            is FavoritesIntent.DeleteFolderOpened -> transitionModal(intent)
            FavoritesIntent.FolderActionDismissed -> transitionModal(FavoritesIntent.FolderActionDismissed)
            is FavoritesIntent.CreateFolderSubmitted -> submitCreateFolder(intent.name)
            is FavoritesIntent.RenameFolderSubmitted -> submitRenameFolder(intent.folderId, intent.name)
            FavoritesIntent.DeleteFolderConfirmed -> submitDeleteFolder()

        }
    }

    private fun selectFolder(folderId: Int) {
        if (_uiState.value.selectedFolderId == folderId) {
            dismissModal()
            return
        }
        _uiState.update {
            it.copy(
                selectedFolderId = folderId,
                selection = FavoritesSelectionState(),
                searchActive = false,
                filter = it.filter.copy(searchText = ""),
                modal = null,
            )
        }
        requestAutomaticSync(folderId)
    }

    private fun updateSearch(query: String) {
        if (_uiState.value.filter.searchText == query) return
        _uiState.update {
            it.copy(
                filter = it.filter.copy(searchText = query),
            )
        }
    }

    private fun exitSearch() {
        _uiState.update {
            it.copy(
                searchActive = false,
                filter = it.filter.copy(searchText = ""),
            )
        }
    }

    private fun applyFilter(intent: FavoritesIntent.FilterApplied) {
        val current = _uiState.value
        if (current.filter.selectedTags == intent.selectedTags &&
            current.filter.selectedAuthors == intent.selectedAuthors &&
            current.filter.tagLogic == intent.tagLogic
        ) {
            _uiState.update { it.copy(modal = null) }
            return
        }
        _uiState.update {
            it.copy(
                filter = FavoritesFilter(
                    searchText = it.filter.searchText,
                    selectedTags = intent.selectedTags,
                    selectedAuthors = intent.selectedAuthors,
                    tagLogic = intent.tagLogic,
                ),
                modal = null,
            )
        }
    }

    private fun longPressComic(comicId: Int) {
        if (_uiState.value.searchActive) exitSearch()
        if (_uiState.value.selection.editing) {
            toggleSelected(comicId)
        } else {
            _uiState.update {
                it.copy(
                    selection = FavoritesSelectionState(
                        editing = true,
                        selectedComicIds = setOf(comicId),
                    )
                )
            }
        }
    }

    private fun toggleSelected(comicId: Int) {
        _uiState.update { state ->
            val ids = if (comicId in state.selection.selectedComicIds) {
                state.selection.selectedComicIds - comicId
            } else {
                state.selection.selectedComicIds + comicId
            }
            state.copy(
                selection = FavoritesSelectionState(
                    editing = ids.isNotEmpty(),
                    selectedComicIds = ids,
                )
            )
        }
    }

    private fun downloadSelected() {
        val accountId = currentAccountId()
        val ids = _uiState.value.selection.selectedComicIds
        if (accountId <= 0 || ids.isEmpty()) return
        viewModelScope.launch {
            downloadSelectedFavorites(accountId, ids)
            clearSelection()
        }
    }

    private fun moveSelected(folderId: Int) {
        val sessionSnapshot = favoriteSession.snapshot()
        val ids = _uiState.value.selection.selectedComicIds
        if (sessionSnapshot.accountId <= 0 || ids.isEmpty()) return
        dismissModal()
        viewModelScope.launch {
            val result = moveFavorites(sessionSnapshot, ids, folderId)
            toastManager.showAsync(favoriteBatchMessage(result.succeeded, result.failed, "移动"))
            clearSelection()
        }
    }

    private fun uncollectSelected() {
        val sessionSnapshot = favoriteSession.snapshot()
        val ids = _uiState.value.selection.selectedComicIds
        if (sessionSnapshot.accountId <= 0 || ids.isEmpty()) return
        dismissModal()
        viewModelScope.launch {
            val result = uncollectFavorites(sessionSnapshot, ids)
            if (result.succeeded > 0) {
                AppHaptics.deleteMulti()
            }
            toastManager.showAsync(result.message ?: favoriteBatchMessage(result.succeeded, result.failed, "取消收藏"))
            clearSelection()
        }
    }

    private fun submitCreateFolder(name: String) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val sessionSnapshot = favoriteSession.snapshot()
        if (sessionSnapshot.accountId <= 0) return
        showFolderManagement()
        viewModelScope.launch {
            when (val result = createFavoriteFolder(sessionSnapshot, trimmedName)) {
                is NetWorkResult.Error -> toastManager.showAsync(result.message)
                is NetWorkResult.Success -> {
                    val refreshed = loadFavoriteFolderChoices.refresh(sessionSnapshot)
                    if (!favoriteSession.isCurrent(sessionSnapshot)) return@launch
                    val visible = refreshed is NetWorkResult.Success && trimmedName in refreshed.data.values
                    toastManager.showAsync(
                        if (visible) "创建成功" else "收藏夹已创建，列表暂未更新；请关闭弹窗后下拉刷新",
                    )
                }
            }
        }
    }

    private fun submitRenameFolder(folderId: Int, name: String) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val sessionSnapshot = favoriteSession.snapshot()
        if (sessionSnapshot.accountId <= 0) return
        showFolderManagement()
        viewModelScope.launch {
            when (val result = renameFavoriteFolder(sessionSnapshot, folderId, trimmedName)) {
                is NetWorkResult.Error -> toastManager.showAsync(result.message)
                is NetWorkResult.Success -> {
                    requestAutomaticSync()
                    toastManager.showAsync("重命名成功")
                    showFolderManagement()
                }
            }
        }
    }

    private fun submitDeleteFolder() {
        val modal = _uiState.value.modal as? FavoritesModal.DeleteFolder ?: return
        val sessionSnapshot = favoriteSession.snapshot()
        if (sessionSnapshot.accountId <= 0) return
        showFolderManagement()
        viewModelScope.launch {
            when (val result = deleteFavoriteFolder(sessionSnapshot, modal.folderId)) {
                is NetWorkResult.Error -> toastManager.showAsync(result.message)
                is NetWorkResult.Success -> {
                    if (_uiState.value.selectedFolderId == modal.folderId) {
                        _uiState.update { it.copy(selectedFolderId = 0) }
                    }
                    requestAutomaticSync()
                    toastManager.showAsync("删除成功")
                }
            }
        }
    }

    private fun showFolderManagement() {
        _uiState.update { it.copy(modal = FavoritesModal.FolderManagement) }
    }

    private fun transitionModal(intent: FavoritesIntent) {
        _uiState.update { state ->
            state.copy(
                modal = reduceFavoritesModal(
                    current = state.modal,
                    intent = intent,
                    hasSelection = state.selection.selectedComicIds.isNotEmpty(),
                )
            )
        }
    }

    private fun dismissModal() {
        _uiState.update { it.copy(modal = null) }
    }

    private fun clearSelection() {
        _uiState.update { it.copy(selection = FavoritesSelectionState()) }
    }

    private fun clearTransientState() {
        _uiState.update {
            it.copy(
                searchActive = false,
                filter = it.filter.copy(searchText = ""),
                selection = FavoritesSelectionState(),
                modal = null,
            )
        }
    }

    private fun requestAutomaticSync(folderId: Int = _uiState.value.selectedFolderId) {
        syncController.request(FavoriteSyncRequestKind.AUTO, folderId)
    }

    private fun currentAccountId(): Int = favoriteSession.currentAccountId()

    private fun allowNetworkFeature(): Boolean {
        if (!localMode.isLocalMode) return true
        toastManager.showAsync(com.par9uet.jm.core.model.LOCAL_MODE_UNAVAILABLE_MESSAGE)
        return false
    }
}

private const val MAX_PRESERVED_REFRESH_LOAD_SIZE = 1_000

/**
 * Room 失效重建 PagingSource 时，Paging 3 在 `enablePlaceholders = false` 且 `getRefreshKey = null`
 * 下默认只重拉首屏 48 条；若用户已向下滚动超过 48 条，列表会瞬间收缩并把视口强制对齐。
 * 这里在 `getRefreshKey` 中记录当前视口锚点深度，下一次 `Refresh(key = null)` 一次性加载到
 * 覆盖原视口的条数，避免同步完成时网格回跳或强制对齐。
 */
private class ScrollPreservingPagingSource(
    private val delegate: PagingSource<Int, Comic>,
    private val refreshLoadSizeHint: AtomicInteger,
) : PagingSource<Int, Comic>() {
    init {
        delegate.registerInvalidatedCallback { invalidate() }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val effectiveParams: LoadParams<Int> = if (params is LoadParams.Refresh && params.key == null) {
            val hinted = refreshLoadSizeHint.getAndSet(0)
            if (hinted > params.loadSize) {
                LoadParams.Refresh<Int>(
                    key = null,
                    loadSize = hinted,
                    placeholdersEnabled = params.placeholdersEnabled,
                )
            } else {
                params
            }
        } else {
            params
        }
        return delegate.load(effectiveParams)
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? {
        val anchor = state.anchorPosition
        if (anchor != null) {
            val needed = (anchor + state.config.pageSize)
                .coerceAtLeast(state.config.initialLoadSize)
                .coerceAtMost(MAX_PRESERVED_REFRESH_LOAD_SIZE)
            refreshLoadSizeHint.set(needed)
        }
        return delegate.getRefreshKey(state)
    }
}

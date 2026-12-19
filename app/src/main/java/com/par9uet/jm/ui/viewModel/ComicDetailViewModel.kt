package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import com.par9uet.jm.ui.pagingSource.remotePagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.par9uet.jm.contentfilter.filterBlockedComments
import com.par9uet.jm.data.models.Comment
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicChapter
import com.par9uet.jm.download.coordinator.DownloadManager
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.model.FavoriteSessionSnapshot
import com.par9uet.jm.favorites.usecase.CollectFavorite
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import com.par9uet.jm.favorites.usecase.ObserveLocalFavorite
import com.par9uet.jm.favorites.usecase.UncollectFavorites
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.ui.pagingSource.CommentPagingSource
import com.par9uet.jm.core.AppHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val COMMENT_ERROR_VISIBLE_MILLIS = 5_000L

/** 保留最近访问的漫画评论缓存数（activity 级 VM，避免无界增长）。 */
private const val COMMENT_PAGER_CACHE_SIZE = 8

class ComicDetailViewModel(
    private val comicRepository: ComicRepository,
    private val toastManager: ToastManager,
    private val favoriteSession: FavoriteSession,
    private val collectFavorite: CollectFavorite,
    private val uncollectFavorites: UncollectFavorites,
    private val observeLocalFavorite: ObserveLocalFavorite,
    private val downloadManager: DownloadManager,
    private val userManager: com.par9uet.jm.session.UserManager,
    private val readHistoryManager: com.par9uet.jm.storage.ReadHistoryManager,
    private val contentPreferences: com.par9uet.jm.storage.ContentPreferences,
    private val localMode: com.par9uet.jm.core.model.ConnectionModeStatus,
    private val localBrowseHistory: com.par9uet.jm.storage.LocalBrowseHistoryManager,
    private val loadFavoriteFolderChoices: LoadFavoriteFolderChoices,
    private val moveFavorites: MoveFavorites,
    private val consumeFavoriteFolderHint: () -> Boolean,
) : ViewModel() {
    /** Detail / chapter / relate screens collect auth + history + filters via the VM. */
    val isLocalModeFlow = localMode.isLocalModeFlow
    val authState = userManager.authState
    val readHistoryState = readHistoryManager.readHistoryState
    val blockedTags = contentPreferences.blockedTags

    fun toast(msg: String) {
        toastManager.showAsync(msg)
    }

    fun lastReadChapterId(comic: Comic): Int? =
        readHistoryManager.lastReadChapterId(comic)

    fun readChapterIdsForComic(comic: Comic): Set<Int> =
        readHistoryManager.readChapterIds(readHistoryManager.historyKey(comic, comic.id))

    private val _comicDetailState = MutableStateFlow<CommonUIState<Comic>>(
        CommonUIState(
            isLoading = true,
        )
    )
    val comicDetailState = _comicDetailState.asStateFlow()

    /** Comic id whose FULL detail has been fetched; a seed-only comic is not enough. */
    private var fullDetailComicId: Int? = null
    private var currentDetailLoadJob: Job? = null
    private var detailRequestGeneration = 0L
    private var requestedDetailId: Int? = null

    /**
     * Seeds the state with the list-item the user just tapped so cover/title/author render on
     * the FIRST frame, then refreshes full detail in the background.
     */
    fun prepareDetail(comic: Comic) {
        currentDetailLoadJob?.cancel()
        detailRequestGeneration++
        requestedDetailId = null
        _comicDetailState.value = CommonUIState(
            data = comic,
            isLoading = true,
        )
        ensureFullComicDetail(comic.id)
    }

    /** Fetches full detail unless it is already loaded for this exact comic id. */
    private fun ensureFullComicDetail(id: Int) {
        if (fullDetailComicId == id && _comicDetailState.value.data?.id == id &&
            !_comicDetailState.value.isLoading
        ) {
            return
        }
        getComicDetail(id)
    }

    fun getComicDetail(id: Int) {
        currentDetailLoadJob?.cancel()
        val requestGeneration = ++detailRequestGeneration
        requestedDetailId = id
        observeLocalFavoriteFlag(id)
        val currentState = _comicDetailState.value
        val hasMatchingSeed = currentState.data?.id == id
        if (!hasMatchingSeed) {
            fullDetailComicId = null
            _comicDetailState.value = CommonUIState(isLoading = true)
        } else {
            _comicDetailState.value = currentState.copy(
                isLoading = true,
                isError = false,
                errorMsg = "",
            )
        }
        currentDetailLoadJob = viewModelScope.launch {
            val data = comicRepository.getComicDetail(id)
            if (requestGeneration != detailRequestGeneration || requestedDetailId != id) {
                return@launch
            }
            when (data) {
                is NetWorkResult.Error -> {
                    val state = _comicDetailState.value
                    if (state.data?.id == id) {
                        // Keep only a matching seed visible; surface the failure non-blockingly.
                        _comicDetailState.value = state.copy(
                            isLoading = false,
                            isError = false,
                            errorMsg = data.message,
                        )
                    } else {
                        _comicDetailState.value = CommonUIState(
                            isLoading = false,
                            isError = true,
                            errorMsg = data.message,
                        )
                    }
                }

                is NetWorkResult.Success -> {
                    val state = _comicDetailState.value
                    if (state.data == null || state.data.id == id) {
                        fullDetailComicId = id
                        _comicDetailState.value = state.copy(
                            data = data.data.copy(isCollect = localFavoriteFlag ?: state.data?.isCollect ?: false),
                            isError = false,
                            errorMsg = "",
                        )
                        readHistoryManager.recordSeries(data.data)
                        if (localMode.isLocalMode) {
                            val historyComic = readHistoryManager.seriesComic(data.data.id)
                                ?: readHistoryManager.seriesComicForChapter(data.data.id)
                                ?: data.data
                            localBrowseHistory.record(favoriteSession.currentAccountId(), historyComic)
                        }
                    }
                }
            }
            if (requestGeneration == detailRequestGeneration && requestedDetailId == id) {
                _comicDetailState.update { it.copy(isLoading = false) }
            }
        }
    }

    private val _collectComicState = MutableStateFlow(CommonUIState(data = null))
    val collectComicState = _collectComicState.asStateFlow()

    private val folderPicker = FavoriteFolderPicker(
        viewModelScope, favoriteSession, localMode, loadFavoriteFolderChoices, collectFavorite, moveFavorites, toastManager,
    )
    internal val favoriteFolderPicker = folderPicker.state

    fun openFavoriteFolderPicker(id: Int) {
        if (!_collectComicState.value.isLoading && _comicDetailState.value.data?.id == id) {
            folderPicker.open(id)
        }
    }

    fun dismissFavoriteFolderPicker(id: Int) = folderPicker.dismiss(id)

    fun collectToFolder(id: Int, folderId: Int) {
        if (_collectComicState.value.isLoading) return
        val comic = _comicDetailState.value.data?.takeIf { it.id == id } ?: return
        folderPicker.choose(comic, folderId) {
            consumeFavoriteFolderHint()
            markFavorite(id)
        }
    }

    private fun markFavorite(id: Int) {
        _comicDetailState.update { state ->
            val comic = state.data?.takeIf { it.id == id } ?: return@update state
            state.copy(data = comic.copy(isCollect = true))
        }
    }

    private suspend fun commitFavoriteUiIfCurrent(
        snapshot: FavoriteSessionSnapshot,
        block: () -> Unit,
    ): Boolean = favoriteSession.withCurrentSession(snapshot) {
        block()
        true
    } == true

    private fun showStaleFavoriteAction() {
        _collectComicState.update {
            it.copy(isError = true, errorMsg = "登录状态已变化，请重试")
        }
    }

    private var localFavoriteJob: Job? = null
    private var localFavoriteFlag: Boolean? = null

    /**
     * 「已收藏」只认本地收藏快照，不看详情接口的 `is_favorite`：后者在多端互踢、换设备或
     * 同步落后时会与本地不一致，表现为「明明收藏了却显示未收藏」。
     *
     * 首个本地快照到达前保留当前漫画的收藏标记，避免详情缓存先返回时把已收藏重置为未收藏。
     */
    private fun observeLocalFavoriteFlag(albumId: Int) {
        localFavoriteJob?.cancel()
        localFavoriteFlag = null
        localFavoriteJob = viewModelScope.launch {
            observeLocalFavorite(albumId).collect { isFavorite ->
                localFavoriteFlag = isFavorite
                _comicDetailState.update { state ->
                    val data = state.data?.takeIf { it.id == albumId } ?: return@update state
                    if (data.isCollect == isFavorite) {
                        state
                    } else {
                        state.copy(data = data.copy(isCollect = isFavorite))
                    }
                }
            }
        }
    }

    private fun launchFavoriteAction(block: suspend () -> Unit) {
        if (_collectComicState.value.isLoading || folderPicker.isSubmitting) return
        _collectComicState.update { it.copy(isLoading = true, isError = false, errorMsg = "") }
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _collectComicState.update {
                    it.copy(isError = true, errorMsg = error.message ?: "收藏操作失败，请重试")
                }
            } finally {
                _collectComicState.update { it.copy(isLoading = false) }
                val state = _collectComicState.value
                if (state.isError) toastManager.showAsync(state.errorMsg ?: "收藏操作失败，请重试")
            }
        }
    }

    fun collect(id: Int) {
        launchFavoriteAction {
            // One snapshot guards the whole action: remote and local writes both belong
            // to the account captured here, never to whoever is active after a mid-flight switch.
            val snapshot = favoriteSession.snapshot()
            val comic = _comicDetailState.value.data?.takeIf { it.id == id }
            if (comic == null) {
                _collectComicState.update {
                    it.copy(isLoading = false, isError = true, errorMsg = "漫画信息尚未加载")
                }
                return@launchFavoriteAction
            }
            when (val result = collectFavorite(snapshot, comic)) {
                is NetWorkResult.Error -> {
                    _collectComicState.update {
                        it.copy(
                            isError = true,
                            errorMsg = result.message
                        )
                    }
                }

                is NetWorkResult.Success -> {
                    val hasFolderHint = !localMode.isLocalMode && try {
                        loadFavoriteFolderChoices.hasCachedFolders(snapshot)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        false
                    }
                    val committed = commitFavoriteUiIfCurrent(snapshot) {
                        AppHaptics.success()
                        val showHint = hasFolderHint && consumeFavoriteFolderHint()
                        toastManager.showAsync(if (showHint) "收藏成功，长按爱心可选收藏夹" else "收藏成功")
                        markFavorite(id)
                    }
                    if (!committed) showStaleFavoriteAction()
                }
            }
        }
    }

    fun unCollect(id: Int) {
        launchFavoriteAction {
            // Same session-bound discipline as collect: the canonical L3 use case owns both
            // the remote toggle and the local removal, for the snapshot's account only.
            val snapshot = favoriteSession.snapshot()
            val batch = uncollectFavorites(snapshot, listOf(id))
            when {
                batch.succeeded > 0 -> {
                    val committed = commitFavoriteUiIfCurrent(snapshot) {
                        AppHaptics.tick()
                        toastManager.showAsync("取消收藏成功")
                        _comicDetailState.update { state ->
                            val currentData = state.data?.takeIf { it.id == id }
                            if (currentData != null) {
                                state.copy(data = currentData.copy(isCollect = false))
                            } else {
                                state
                            }
                        }
                    }
                    if (!committed) showStaleFavoriteAction()
                }

                else -> _collectComicState.update {
                    val message = if (favoriteSession.isCurrent(snapshot)) {
                        batch.message ?: "取消收藏失败，请重试"
                    } else {
                        "登录状态已变化，请重试"
                    }
                    it.copy(isError = true, errorMsg = message)
                }
            }
        }
    }

    /** Fire-and-forget: DownloadManager owns scope, toast, and enqueue. */
    fun downloadComic(comic: Comic) {
        downloadManager.downloadComic(comic)
    }

    fun downloadChapters(comic: Comic, chapters: List<ComicChapter>) {
        downloadManager.downloadChapters(comic, chapters)
    }

    fun reset(id: Int?) {
        val currentDataId = _comicDetailState.value.data?.id
        if (id != null && currentDataId == id &&
            (fullDetailComicId == id || _comicDetailState.value.isLoading)
        ) {
            return
        }
        currentDetailLoadJob?.cancel()
        localFavoriteJob?.cancel()
        detailRequestGeneration++
        requestedDetailId = null
        fullDetailComicId = null
        _comicDetailState.update {
            CommonUIState(
                isLoading = true,
            )
        }
    }

    private fun currentAccountId(): Int = favoriteSession.currentAccountId()

    // Per-comic cached flows: the detail screen is activity-scoped and reused across comic
    // ids, so each id gets its OWN cachedIn flow — a single shared one would replay the
    // previous comic's pages while the new refresh is loading. Returning from the reader
    // re-collects the cached flow and shows loaded pages immediately (no skeleton); the
    // screen refreshes in the background only after the first page gets stale.
    private inner class CommentPager(comicId: Int) {
        @Volatile var refreshedAt: Long? = null
        val pages = Pager(
            config = remotePagingConfig,
            pagingSourceFactory = {
                CommentPagingSource { page ->
                    comicRepository.getCommentList(page, comicId).also { result ->
                        if (page == 1 && result is NetWorkResult.Success) refreshedAt = System.nanoTime()
                    }
                }
            },
        ).flow.cachedIn(viewModelScope).combine(contentPreferences.blockedCommentKeywords) { pages, keywords ->
            pages.filterBlockedComments(keywords)
        }
    }

    private val commentPagerCache = object : LinkedHashMap<Int, CommentPager>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CommentPager>): Boolean =
            size > COMMENT_PAGER_CACHE_SIZE
    }

    fun commentPager(comicId: Int): Flow<PagingData<Comment>> =
        commentPagerCache.getOrPut(comicId) { CommentPager(comicId) }.pages

    fun shouldRefreshComments(comicId: Int): Boolean {
        val last = commentPagerCache[comicId]?.refreshedAt ?: return false
        return System.nanoTime() - last >= java.util.concurrent.TimeUnit.MINUTES.toNanos(1)
    }

    private val _commentComicState = MutableStateFlow(CommonUIState(data = null))
    val commentComicState = _commentComicState.asStateFlow()
    private val commentSubmissionGate = CommentSubmissionGate()
    private var commentErrorClearJob: Job? = null

    /**
     * Inline comment errors are transient: each new error cancels the previous clear job and
     * schedules a fresh ~5s timeout. Success and new submissions clear the message immediately.
     */
    private fun showTransientCommentError(message: String) {
        commentErrorClearJob?.cancel()
        _commentComicState.update {
            it.copy(isError = true, errorMsg = message)
        }
        commentErrorClearJob = viewModelScope.launch {
            delay(COMMENT_ERROR_VISIBLE_MILLIS)
            _commentComicState.update {
                it.copy(isError = false, errorMsg = "")
            }
        }
    }

    private fun clearCommentError() {
        commentErrorClearJob?.cancel()
        commentErrorClearJob = null
        _commentComicState.update {
            it.copy(isError = false, errorMsg = "")
        }
    }

    fun comment(
        content: String,
        comicId: Int,
        commentId: Int? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        if (content.isBlank() || !commentSubmissionGate.tryAcquire()) return
        clearCommentError()
        _commentComicState.update {
            it.copy(isLoading = true)
        }
        viewModelScope.launch {
            try {
                when (val data = comicRepository.comment(content, comicId, commentId)) {
                    is NetWorkResult.Error -> {
                        showTransientCommentError(data.message.ifBlank { "发送评论失败" })
                        toastManager.showAsync(data.message)
                    }

                    is NetWorkResult.Success -> {
                        if (data.data.isSuccess) {
                            toastManager.showAsync(data.data.message.ifBlank { "发送成功" })
                            onSuccess?.invoke()
                        } else {
                            val message = data.data.message.ifBlank { "发送评论失败" }
                            showTransientCommentError(message)
                            toastManager.showAsync(message)
                        }
                    }
                }
            } finally {
                commentSubmissionGate.release()
                _commentComicState.update {
                    it.copy(isLoading = false)
                }
            }
        }
    }

}

package com.par9uet.jm.ui.viewModel
import com.par9uet.jm.reader.readerPageKey
import com.par9uet.jm.reader.toReaderPage

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicChapter
import com.par9uet.jm.data.models.ComicPicImageState
import com.par9uet.jm.download.coordinator.DownloadManager
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.usecase.CollectFavorite
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import com.par9uet.jm.favorites.usecase.ObserveLocalFavorite
import com.par9uet.jm.favorites.usecase.UncollectFavorites
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.reader.molecule.LoadLocalChapter
import com.par9uet.jm.reader.ReaderPagePipeline
import com.par9uet.jm.reader.ReaderPageKey
import com.par9uet.jm.reader.readerPrefetchPlan
import com.par9uet.jm.storage.ReaderPreferences
import com.par9uet.jm.storage.ReadHistoryManager
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.core.AppHaptics
import com.par9uet.jm.utils.log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** UI-facing decode result; screens never touch ReaderImagePipeline. */
data class LoadedPageImage(
    val bitmap: ImageBitmap,
    val aspectRatio: Float,
)

class ComicReadViewModel internal constructor(
    private val comicRepository: ComicRepository,
    private val readerImagePipeline: ReaderPagePipeline,
    private val readerPreferences: ReaderPreferences,
    private val loadLocalChapter: LoadLocalChapter,
    private val toastManager: ToastManager,
    private val readHistoryManager: ReadHistoryManager,
    private val favoriteSession: FavoriteSession,
    private val observeLocalFavorite: ObserveLocalFavorite,
    private val collectFavorite: CollectFavorite,
    private val uncollectFavorites: UncollectFavorites,
    private val downloadManager: DownloadManager,
    private val userManager: com.par9uet.jm.session.UserManager,
    private val readerResumeManager: com.par9uet.jm.storage.ReaderResumeManager,
    private val localMode: com.par9uet.jm.core.model.ConnectionModeStatus,
    private val localBrowseHistory: com.par9uet.jm.storage.LocalBrowseHistoryManager,
    loadFavoriteFolderChoices: LoadFavoriteFolderChoices,
    moveFavorites: MoveFavorites,
) : ViewModel() {
    /** Reader screen collects prefs/auth/history through the VM instead of getKoin. */
    val readMode = readerPreferences.readMode
    val readTapMode = readerPreferences.readTapMode
    val authState = userManager.authState
    val readHistoryState = readHistoryManager.readHistoryState
    /** 切网代次：网络环境切换后通知阅读内页中已失败的图片自动重试。 */
    val networkGeneration get() = readerImagePipeline.networkGeneration
    private val _manualRetryGeneration = MutableStateFlow(0L)
    val manualRetryGeneration = _manualRetryGeneration.asStateFlow()

    fun retryFailedPages() {
        _manualRetryGeneration.value += 1L
    }

    fun historyKey(comic: Comic?, fallbackId: Int): Int =
        readHistoryManager.historyKey(comic, fallbackId)

    fun lastReadPageIndex(comicKey: Int, chapterId: Int): Int =
        readHistoryManager.lastReadPageIndex(comicKey, chapterId)

    fun saveReadProgress(comicKey: Int, chapterId: Int, pageIndex: Int, pageCount: Int) =
        readHistoryManager.saveReadProgress(comicKey, chapterId, pageIndex, pageCount)

    fun readChapterIds(comicKey: Int): Set<Int> =
        readHistoryManager.readChapterIds(comicKey)

    fun beginReading(chapterId: Int, localOnly: Boolean) =
        readerResumeManager.beginReading(chapterId, localOnly)

    fun markReading(chapterId: Int, localOnly: Boolean) =
        readerResumeManager.markReading(chapterId, localOnly)

    fun endReading(chapterId: Int, localOnly: Boolean) =
        readerResumeManager.endReading(chapterId, localOnly)

    /** Foreground visible-page decode for ComicPicImage; parent passes this as a lambda. */
    suspend fun loadPageImage(state: ComicPicImageState): LoadedPageImage {
        val loaded = readerImagePipeline.loadVisiblePage(state.toReaderPage())
        state.updateAspectRatio(loaded.aspectRatio)
        return LoadedPageImage(loaded.bitmap.asImageBitmap(), loaded.aspectRatio)
    }

    var isShowToolBar = mutableStateOf(false)
    var currentIndexState = mutableIntStateOf(0)
    var loadedComicId = mutableIntStateOf(-1)
    var readHistoryComicId = mutableIntStateOf(-1)
    private val _comicPicState = MutableStateFlow(
        CommonUIState<List<ComicPicImageState>>(
            isLoading = true
        )
    )
    val comicPicState = _comicPicState.asStateFlow()
    private val _comicDetailState = MutableStateFlow(CommonUIState<Comic>())
    val comicDetailState = _comicDetailState.asStateFlow()
    private val _localChapterList = MutableStateFlow<List<ComicChapter>>(emptyList())
    val localChapterList = _localChapterList.asStateFlow()

    val size: Int get() = _comicPicState.value.data?.size ?: 0

    private val activePrefetchJobs = mutableMapOf<ReaderPageKey, Job>()
    private var prefetchScheduleKeys = emptyList<ReaderPageKey>()
    private var prefetchScheduleSourceOnly = false
    private var prefetchScheduleParallelism = 1
    private var prefetchGate = Semaphore(1)
    private var foregroundLoadJob: Job? = null
    private var foregroundIndex: Int? = null
    private var lastScheduledIndex: Int? = null
    private var lastDirection = 1
    private var directionStreak = 0
    private var lastDirectionAtMillis = 0L
    private var pageVelocity = 0f

    fun getComicDetail(comicId: Int, historyId: Int = -1) {
        observeLocalFavoriteFlag(comicId)
        viewModelScope.launch {
            _comicDetailState.update {
                it.copy(
                    isLoading = true,
                    isError = false,
                    errorMsg = ""
                )
            }
            // 若已知归属历史 key（传入 hint 或本地历史已有记录），先就地恢复 readHistoryComicId，
            // 让页表先到时直接跳到上次阅读页码，无需等待详情接口返回后再调度首图。
            val knownKey = historyId.takeIf { it > 0 }
                ?: readHistoryManager.existingHistoryKeyForChapter(comicId)
            if (knownKey != null) {
                readHistoryComicId.intValue = readHistoryManager.markRead(knownKey, comicId)
            }
            when (val data = comicRepository.getComicDetail(comicId)) {
                is NetWorkResult.Error -> {
                    val key = historyId.takeIf { it > 0 }
                        ?: readHistoryManager.seriesComicForChapter(comicId)?.id
                        ?: comicId
                    readHistoryComicId.intValue = readHistoryManager.markRead(key, comicId)
                    _comicDetailState.update {
                        it.copy(
                            isError = true,
                            errorMsg = data.message
                        )
                    }
                }

                is NetWorkResult.Success -> {
                    val comic = data.data
                    val key = historyId.takeIf { it > 0 }
                        ?: readHistoryManager.seriesComicForChapter(comicId)?.id
                        ?: readHistoryManager.historyKey(comic, comicId)
                    readHistoryComicId.intValue = readHistoryManager.markRead(key, comicId)
                    if (localMode.isLocalMode) {
                        val historyComic = readHistoryManager.seriesComic(key)
                            ?: comic.takeIf { key == comicId }
                            ?: comic.copy(id = key)
                        localBrowseHistory.record(favoriteSession.currentAccountId(), historyComic)
                    }
                    _comicDetailState.update {
                        it.copy(
                            data = comic
                        )
                    }
                }
            }
            _comicDetailState.update {
                it.copy(isLoading = false)
            }
        }
    }

    fun clearComicDetail() {
        localFavoriteJob?.cancel()
        _comicDetailState.update { CommonUIState() }
    }

    fun collect(comicId: Int) {
        updateCollectState(comicId, true)
    }

    fun unCollect(comicId: Int) {
        updateCollectState(comicId, false)
    }

    private var imageLoadJob: Job? = null
    private var imageLoadGeneration = 0L
    private var favoriteActionRunning = false
    private var localFavoriteJob: Job? = null
    private val folderPicker = FavoriteFolderPicker(
        viewModelScope, favoriteSession, localMode, loadFavoriteFolderChoices, collectFavorite, moveFavorites, toastManager,
    )
    internal val favoriteFolderPicker = folderPicker.state

    fun openFavoriteFolderPicker(comicId: Int) {
        if (!favoriteActionRunning && _comicDetailState.value.data?.id == comicId) {
            folderPicker.open(comicId)
        }
    }

    fun dismissFavoriteFolderPicker(comicId: Int) = folderPicker.dismiss(comicId)

    fun collectToFolder(comicId: Int, folderId: Int) {
        if (favoriteActionRunning) return
        val comic = _comicDetailState.value.data?.takeIf { it.id == comicId } ?: return
        folderPicker.choose(comic, folderId) { setFavoriteFlag(comicId, true) }
    }

    private fun setFavoriteFlag(comicId: Int, collected: Boolean) {
        _comicDetailState.update { state ->
            val comic = state.data?.takeIf { it.id == comicId } ?: return@update state
            state.copy(data = comic.copy(isCollect = collected))
        }
    }

    /**
     * 阅读器的「已收藏」也只认本地收藏快照，理由同详情页：云端 `is_favorite` 在多端互踢、
     * 换设备或同步落后时会与本地不一致。阅读器会自己拉一次详情，所以在这里同样订阅一次。
     */
    private fun observeLocalFavoriteFlag(albumId: Int) {
        localFavoriteJob?.cancel()
        localFavoriteJob = viewModelScope.launch {
            observeLocalFavorite(albumId).collect { isFavorite ->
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

    private fun updateCollectState(comicId: Int, targetCollect: Boolean) {
        if (favoriteActionRunning || folderPicker.isSubmitting) return
        val comic = _comicDetailState.value.data?.takeIf { it.id == comicId } ?: return
        if (comic.isCollect == targetCollect) return
        val snapshot = favoriteSession.snapshot()
        favoriteActionRunning = true
        viewModelScope.launch {
            try {
                val result = if (targetCollect) {
                    collectFavorite(snapshot, comic)
                } else {
                    val batch = uncollectFavorites(snapshot, listOf(comicId))
                    if (batch.succeeded > 0) NetWorkResult.Success(Unit)
                    else NetWorkResult.Error(batch.message ?: "取消收藏失败，请重试")
                }
                when (result) {
                    is NetWorkResult.Error -> {
                        toastManager.showAsync(result.message)
                    }
                    is NetWorkResult.Success -> {
                        favoriteSession.withCurrentSession(snapshot) {
                            if (targetCollect) AppHaptics.success() else AppHaptics.tick()
                            toastManager.showAsync(if (targetCollect) "收藏成功" else "取消收藏成功")
                            setFavoriteFlag(comicId, targetCollect)
                        } ?: toastManager.showAsync("登录状态已变化，请重试")
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toastManager.showAsync(error.message ?: "收藏操作失败，请重试")
            } finally {
                favoriteActionRunning = false
            }
        }
    }

    fun getComicPicList(comicId: Int, onSuccess: (() -> Unit)? = null) {
        imageLoadJob?.cancel()
        val generation = ++imageLoadGeneration
        imageLoadJob = viewModelScope.launch {
            _localChapterList.value = emptyList()
            _comicPicState.update {
                it.copy(
                    isLoading = true,
                    isError = false,
                    errorMsg = ""
                )
            }
            resetReaderRequests()
            val data = comicRepository.getComicPicList(comicId)
            if (generation != imageLoadGeneration) return@launch
            when (data) {
                is NetWorkResult.Error -> {
                    _comicPicState.update {
                        it.copy(
                            isError = true,
                            errorMsg = data.message
                        )
                    }
                }

                is NetWorkResult.Success -> {
                    val pages = data.data.urls.mapIndexed { index, item ->
                        ComicPicImageState(
                            index,
                            comicId,
                            item,
                            data.data.scrambleId,
                            data.data.speed,
                            imageFetcher = {
                                comicRepository.downloadImageBytes(comicId, index)
                            }
                        )
                    }
                    _comicPicState.update {
                        it.copy(
                            data = pages,
                        )
                    }
                    onSuccess?.invoke()
                }
            }
            _comicPicState.update {
                it.copy(
                    isLoading = false
                )
            }
        }
    }

    fun getLocalComicPicList(comicId: Int, onSuccess: (() -> Unit)? = null) {
        imageLoadJob?.cancel()
        val generation = ++imageLoadGeneration
        imageLoadJob = viewModelScope.launch {
            _comicPicState.update { it.copy(isLoading = true, isError = false, errorMsg = "") }
            resetReaderRequests()
            try {
                val chapter = loadLocalChapter(comicId)
                if (generation != imageLoadGeneration) return@launch
                readHistoryComicId.intValue = readHistoryManager.markRead(chapter.groupId, comicId)
                _localChapterList.value = chapter.chapters
                check(chapter.imagePaths.isNotEmpty()) { "未找到本地缓存图片" }
                if (localMode.isLocalMode) {
                    localBrowseHistory.record(
                        favoriteSession.currentAccountId(),
                        Comic.create(chapter.groupId, chapter.comicName, chapter.authorList),
                    )
                }
                _comicPicState.update {
                    it.copy(
                        data = chapter.imagePaths.mapIndexed { index, path ->
                            ComicPicImageState(index, comicId, path, Int.MAX_VALUE, "1")
                        },
                        isLoading = false,
                    )
                }
                onSuccess?.invoke()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _comicPicState.update {
                    it.copy(isLoading = false, isError = true, errorMsg = error.message ?: "本地缓存加载失败")
                }
            }
        }
    }

    /** 仅在后台静默预解码单页到内存缓存，不触发周围多页预取风暴，用于入场转场期间预热首屏目标页。 */
    fun preloadTargetPage(index: Int) {
        if (size <= 0 || index !in 0 until size) return
        loadVisible(index)
    }

    fun decodeIndex(index: Int, @Suppress("UNUSED_PARAMETER") context: Context) {
        if (size <= 0 || index !in 0 until size) return
        val previous = lastScheduledIndex
        val direction = updateDirection(index)
        val jumpDistance = previous?.let { abs(index - it) } ?: 0
        loadVisible(index)
        schedulePrefetch(index, direction, jumpDistance, index, index)
    }

    fun decodeVisibleRange(
        firstIndex: Int,
        lastIndex: Int,
        @Suppress("UNUSED_PARAMETER") context: Context,
    ) {
        if (size <= 0) return
        val visibleStart = min(firstIndex, lastIndex).coerceIn(0, size - 1)
        val visibleEnd = max(firstIndex, lastIndex).coerceIn(0, size - 1)
        val previous = lastScheduledIndex
        val anchor = when {
            previous == null -> visibleEnd
            visibleEnd > previous -> visibleEnd
            visibleStart < previous -> visibleStart
            lastDirection >= 0 -> visibleEnd
            else -> visibleStart
        }
        val direction = updateDirection(anchor)
        val jumpDistance = previous?.let { abs(anchor - it) } ?: 0
        loadVisible(anchor)
        schedulePrefetch(anchor, direction, jumpDistance, visibleStart, visibleEnd)
    }

    fun prev(context: Context) {
        if (size <= 0) return
        hideToolBar()
        val index = max(0, currentIndexState.intValue - 1)
        currentIndexState.intValue = index
        decodeIndex(index, context)
    }

    fun next(context: Context) {
        if (size <= 0) return
        hideToolBar()
        val index = min(size - 1, currentIndexState.intValue + 1)
        currentIndexState.intValue = index
        decodeIndex(index, context)
    }

    private fun updateDirection(index: Int): Int {
        val previous = lastScheduledIndex
        val now = System.currentTimeMillis()
        if (previous == null) {
            lastDirection = 1
            directionStreak = 0
        } else if (index != previous) {
            val direction = if (index > previous) 1 else -1
            val elapsed = (now - lastDirectionAtMillis).coerceAtLeast(1L)
            val instantVelocity = abs(index - previous).toFloat() * 1_000f / elapsed
            pageVelocity = (pageVelocity * 0.65f + instantVelocity * 0.35f).coerceIn(0f, 8f)
            if (direction == lastDirection) {
                directionStreak++
            } else {
                lastDirection = direction
                directionStreak = 1
            }
        }
        lastDirectionAtMillis = now
        lastScheduledIndex = index
        return lastDirection
    }

    private fun loadVisible(index: Int) {
        val page = comicPicState.value.data?.getOrNull(index) ?: return
        if (foregroundLoadJob?.isActive == true && foregroundIndex == index) return
        foregroundLoadJob?.cancel()
        foregroundIndex = index
        foregroundLoadJob = viewModelScope.launch {
            try {
                readerImagePipeline.loadVisiblePage(page.toReaderPage())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                log("load visible index $index failed: ${e.message}")
            }
        }
    }

    private fun schedulePrefetch(
        index: Int,
        direction: Int,
        jumpDistance: Int,
        visibleStart: Int,
        visibleEnd: Int,
    ) {
        val pages = comicPicState.value.data ?: return
        val prefetchCount = readerPreferences.prefetchCount.value
        val policy = readerImagePipeline.adaptivePrefetchPolicy(
            configuredDistance = prefetchCount,
            jumpDistance = jumpDistance,
            directionStreak = directionStreak,
            pageVelocity = pageVelocity,
            turboMode = prefetchCount >= 5,
        )
        val plannedIndices = readerPrefetchPlan(
            currentPageIndex = index,
            pageCount = pages.size,
            distance = policy.distance,
            direction = direction,
            includeOpposite = readerPreferences.readMode.value != "scroll",
            visibleStart = visibleStart,
            visibleEnd = visibleEnd,
        )
        val plannedPages = plannedIndices.mapNotNull { plannedIndex ->
            pages.getOrNull(plannedIndex)?.let { plannedIndex to it }
        }
        val desiredKeys = plannedPages.map { it.second.readerPageKey() }
        val allStillScheduled = desiredKeys.all { activePrefetchJobs[it]?.isActive == true }
        if (
            allStillScheduled &&
            desiredKeys == prefetchScheduleKeys &&
            policy.sourceOnly == prefetchScheduleSourceOnly &&
            policy.parallelism == prefetchScheduleParallelism
        ) {
            return
        }

        val desiredSet = desiredKeys.toSet()
        val staleKeys = (prefetchScheduleKeys.toSet() + activePrefetchJobs.keys) - desiredSet
        staleKeys.forEach { staleKey ->
            activePrefetchJobs.remove(staleKey)?.cancel()
            readerImagePipeline.cancelPrefetch(staleKey)
        }

        if (policy.parallelism != prefetchScheduleParallelism) {
            prefetchGate = Semaphore(policy.parallelism.coerceAtLeast(1))
        }
        val gate = prefetchGate
        val sourceOnly = policy.sourceOnly
        prefetchScheduleKeys = desiredKeys
        prefetchScheduleSourceOnly = sourceOnly
        prefetchScheduleParallelism = policy.parallelism

        // 仍在目标窗口内的页保留其已有下载任务，只为新进入窗口的页补建受并发上限约束的预取协程。
        plannedPages.forEach { (plannedIndex, page) ->
            val key = page.readerPageKey()
            if (activePrefetchJobs[key]?.isActive == true) return@forEach
            val job = viewModelScope.launch {
                gate.withPermit {
                    try {
                        if (sourceOnly) {
                            readerImagePipeline.prefetchPageSource(page.toReaderPage())
                        } else {
                            readerImagePipeline.prefetchPage(page.toReaderPage())
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // Speculative failures remain silent; a later visible request retries because
                        // the failed in-flight entry is removed by the pipeline.
                        log("prefetch index $plannedIndex failed: ${e.message}")
                    }
                }
            }
            activePrefetchJobs[key] = job
            job.invokeOnCompletion {
                if (activePrefetchJobs[key] === job) activePrefetchJobs.remove(key)
            }
        }
    }

    private fun resetReaderRequests() {
        foregroundLoadJob?.cancel()
        foregroundLoadJob = null
        foregroundIndex = null
        activePrefetchJobs.values.toList().forEach { it.cancel() }
        activePrefetchJobs.clear()
        prefetchScheduleKeys.forEach(readerImagePipeline::cancelPrefetch)
        prefetchScheduleKeys = emptyList()
        prefetchScheduleSourceOnly = false
        prefetchScheduleParallelism = 1
        prefetchGate = Semaphore(1)
        readerImagePipeline.cancelAllPrefetch()
        lastScheduledIndex = null
        lastDirection = 1
        directionStreak = 0
        lastDirectionAtMillis = 0L
        pageVelocity = 0f
    }

    fun downloadComic(comic: Comic) {
        downloadManager.downloadComic(comic)
    }

    fun downloadChapters(comic: Comic, chapters: List<ComicChapter>) {
        downloadManager.downloadChapters(comic, chapters)
    }

    fun triggerToolBar() {
        isShowToolBar.value = !isShowToolBar.value
    }

    fun hideToolBar() {
        isShowToolBar.value = false
    }

    fun showToolBar() {
        isShowToolBar.value = true
    }

    override fun onCleared() {
        resetReaderRequests()
    }
}

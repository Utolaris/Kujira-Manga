package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import com.par9uet.jm.ui.pagingSource.remotePagingConfig
import androidx.paging.cachedIn
import com.par9uet.jm.contentfilter.filterBlockedComments
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.session.SessionReadiness
import com.par9uet.jm.contentfilter.filterBlockedTags
import com.par9uet.jm.session.UserContentRepository
import com.par9uet.jm.session.UserSessionSnapshot
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.download.coordinator.DownloadManager
import com.par9uet.jm.storage.ContentPreferences
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.session.UserManager
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.ui.pagingSource.CommentPagingSource
import com.par9uet.jm.utils.log
import com.par9uet.jm.utils.logError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * History multi-select is owned by one session: ids selected under account A must never be
 * submitted (download/delete) under account B. [session] records the owner and is cleared
 * together with the selection whenever [UserManager.sessionState] changes.
 */
data class HistoryEditState(
    val editing: Boolean = false,
    val selectedComicIds: Set<Int> = emptySet(),
    val session: UserSessionSnapshot? = null,
)

internal enum class AccountAccess { OPEN, LOGIN, BLOCKED, WAIT }

class UserViewModel(
    private val userManager: UserManager,
    private val userRepository: UserContentRepository,
    private val toastManager: ToastManager,
    private val contentPreferences: ContentPreferences,
    private val downloadManager: DownloadManager,
    private val miscSettingsPreferences: com.par9uet.jm.storage.MiscSettingsPreferences,
    private val localMode: com.par9uet.jm.core.model.ConnectionModeStatus,
    private val localBrowseHistory: com.par9uet.jm.storage.LocalBrowseHistoryManager,
    private val localModeExit: com.par9uet.jm.core.model.LocalModeExit,
    private val favoriteSyncRequester: com.par9uet.jm.favorites.sync.FavoriteSyncRequester,
    private val readHistoryManager: com.par9uet.jm.storage.ReadHistoryManager,
) : ViewModel() {
    val isLocalMode: kotlinx.coroutines.flow.StateFlow<Boolean> = localMode.isLocalModeFlow
    val localHistoryEntries = kotlinx.coroutines.flow.combine(
        localBrowseHistory.entries,
        userManager.userState,
        readHistoryManager.readHistoryState,
    ) { entries, user, _ ->
        val accountId = user.data?.id
        entries.filter { it.accountId == accountId }
            .map { entry ->
                val series = readHistoryManager.seriesComicForChapter(entry.id)
                if (series == null) entry else entry.copy(
                    id = series.id,
                    name = series.name,
                    authorList = series.authorList,
                )
            }
            .distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Screens collect auth/user through the VM instead of service-locating UserManager. */
    val authState = userManager.authState
    private fun currentProfile() = userManager.userState.value.data
        ?.takeIf { it.id > 0 && authState.value != SessionReadiness.Unauthenticated }
        ?.profile()

    val profile = combine(userManager.userState, authState) { _, _ -> currentProfile() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, currentProfile())
    val blockedTags = contentPreferences.blockedTags
    val misc = miscSettingsPreferences.misc

    fun toast(msg: String) {
        toastManager.showAsync(msg)
    }

    internal fun accountAccess(localHistory: Boolean = false): AccountAccess {
        if (localMode.isLocalMode) {
            if (localHistory) return AccountAccess.OPEN
            toastManager.showAsync(com.par9uet.jm.core.model.LOCAL_MODE_UNAVAILABLE_MESSAGE)
            return AccountAccess.BLOCKED
        }
        return when (authState.value) {
            SessionReadiness.Unauthenticated -> AccountAccess.LOGIN
            SessionReadiness.Authenticated -> AccountAccess.OPEN
            SessionReadiness.Unknown, SessionReadiness.Restoring -> AccountAccess.WAIT
        }
    }

    private val _loginState = MutableStateFlow(CommonUIState(data = null))
    val loginState = _loginState.asStateFlow()
    fun login(username: String, password: String) {
        viewModelScope.launch {
            _loginState.update {
                it.copy(
                    isLoading = true,
                    isError = false,
                    errorMsg = ""
                )
            }
            when (val data = userManager.login(username, password)) {
                is NetWorkResult.Error -> {
                    logError("Login", "manual login failed: ${data.message} kind=${data.kind} code=${data.code}")
                    _loginState.update {
                        it.copy(
                            isError = true,
                            errorMsg = data.message
                        )
                    }
                }

                is NetWorkResult.Success -> {
                    val session = data.data
                    log("Login", "manual login success uid=${session.accountId} localMode=${localMode.isLocalMode}")
                    // 补偿与全量刷新不能阻塞登录。只为确实提交、且仍然有效的这一代会话启动。
                    viewModelScope.launch sync@{
                        if (session != userManager.currentSessionSnapshot()) return@sync
                        if (localMode.isLocalMode) {
                            localModeExit.exitLocalModeAfterLogin(session.accountId, session.generation)
                        }
                        if (!localMode.isLocalMode && session == userManager.currentSessionSnapshot()) {
                            favoriteSyncRequester.initializeForLogin()
                        }
                    }
                }
            }
            _loginState.update {
                it.copy(
                    isLoading = false
                )
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            if (!userManager.clearUser()) toastManager.showAsync("退出登录未能保存，请重试")
        }
    }

    /** API 返回当前可用的全部远端历史，不分页或预取。 */
    data class HistoryState(
        val items: List<Comic> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
    )

    private val _historyState = MutableStateFlow(HistoryState())
    val historyState = _historyState.asStateFlow()

    /** 换号/登出后旧会话的响应不许写进新会话。 */
    private var historyLoadToken = 0
    private var historyLoadJob: Job? = null
    /** 展示的合集 id -> 服务端章节条目；删除/下载仍按原始章节提交。 */
    private var historySourceIds: Map<Int, Set<Int>> = emptyMap()
    private var historySourceComics: Map<Int, List<Comic>> = emptyMap()

    /** 每次进入重新请求最新历史，响应须通过请求代次与会话双重检查。 */
    fun refreshHistory() {
        val current = _historyState.value
        if (current.loading || localMode.isLocalMode) return
        historyLoadJob?.cancel()
        val token = ++historyLoadToken
        clearHistorySelection()
        _historyState.value = current.copy(loading = true, error = null)
        val owner = userManager.currentSessionSnapshot()
        historyLoadJob = viewModelScope.launch {
            if (!isCurrentHistoryLoad(token, owner)) return@launch
            val blockedTagList = contentPreferences.blockedTags.value
            val result = try {
                userRepository.getHistoryComicList()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NetWorkResult.Error(error.message ?: "加载失败，请重试")
            }
            if (!isCurrentHistoryLoad(token, owner)) return@launch
            when (result) {
                is NetWorkResult.Error -> _historyState.update {
                    it.copy(loading = false, error = result.message)
                }
                is NetWorkResult.Success -> {
                    clearHistorySelection()
                    val items = resolveHistoryItems(
                        result.data.distinctBy { it.id }.filterBlockedTags(blockedTagList)
                    )
                    log("History", "received=${result.data.size} displayed=${items.size}")
                    _historyState.value = HistoryState(items = items)
                }
            }
        }
    }

    private fun isCurrentHistoryLoad(token: Int, owner: UserSessionSnapshot): Boolean =
        token == historyLoadToken && owner == userManager.currentSessionSnapshot()

    private fun resolveHistoryItems(items: List<Comic>): List<Comic> {
        val sources = linkedMapOf<Int, MutableList<Comic>>()
        val display = ArrayList<Comic>(items.size)
        items.forEach { comic ->
            val series = readHistoryManager.seriesComicForChapter(comic.id)
            val resolved = series ?: readHistoryManager.seriesIdForChapter(comic.id)?.let {
                comic.copy(seriesId = it.toString())
            } ?: comic
            sources.getOrPut(resolved.id) { mutableListOf() }.add(comic)
            if (display.none { it.id == resolved.id }) display.add(resolved)
        }
        historySourceComics = sources.mapValues { it.value.distinctBy(Comic::id) }
        historySourceIds = historySourceComics.mapValues { (_, comics) -> comics.map(Comic::id).toSet() }
        return display
    }

    private val _historyEditState = MutableStateFlow(HistoryEditState())
    val historyEditState = _historyEditState.asStateFlow()

    init {
        // Session change (account switch / logout / generation bump) owns the selection:
        // publish empty edit state immediately so A's ids cannot outlive A's session.
        viewModelScope.launch {
            userManager.sessionState.collect { session ->
                if (_historyEditState.value.session != null &&
                    _historyEditState.value.session != session
                ) {
                    _historyEditState.value = HistoryEditState()
                }
                // 会话变化重置历史列表：A 的列表绝不带给 B（登出则清空，等下次进入再拉）。
                // 同时作废在途请求，旧会话的响应不许写进新会话。
                historyLoadToken++
                historyLoadJob?.cancel()
                historySourceIds = emptyMap()
                historySourceComics = emptyMap()
                _historyState.value = HistoryState()
            }
        }
    }

    fun enterHistoryEdit(comicId: Int) {
        val session = userManager.currentSessionSnapshot()
        if (session.accountId <= 0) return
        _historyEditState.update { current ->
            // A selection still holding another session's snapshot is already stale.
            val base = if (current.session == null || current.session == session) {
                current
            } else {
                HistoryEditState()
            }
            base.copy(
                editing = true,
                selectedComicIds = base.selectedComicIds + comicId,
                session = session,
            )
        }
    }

    fun toggleHistorySelected(comicId: Int) {
        val session = userManager.currentSessionSnapshot()
        if (session.accountId <= 0) return
        _historyEditState.update { current ->
            val base = if (current.session == null || current.session == session) {
                current
            } else {
                HistoryEditState()
            }
            val selected = if (comicId in base.selectedComicIds) {
                base.selectedComicIds - comicId
            } else {
                base.selectedComicIds + comicId
            }
            base.copy(
                editing = selected.isNotEmpty(),
                selectedComicIds = selected,
                session = if (selected.isEmpty()) null else session,
            )
        }
    }

    fun clearHistorySelection() {
        _historyEditState.update { HistoryEditState() }
    }

    fun deleteHistoryComics(comics: List<Comic>) {
        if (comics.isEmpty()) return
        if (localMode.isLocalMode) {
            val session = userManager.currentSessionSnapshot()
            if (session.accountId <= 0 || _historyEditState.value.session != session) {
                toastManager.showAsync("会话已切换，未继续删除")
                clearHistorySelection()
                return
            }
            val ids = comics.flatMap { comic ->
                buildSet {
                    add(comic.id)
                    addAll(readHistoryManager.readChapterIds(comic.id))
                }
            }
            val saved = localBrowseHistory.delete(session.accountId, ids)
            toastManager.showAsync(if (saved) "已删除 ${comics.size} 条历史记录" else "本地历史删除失败，请重试")
            clearHistorySelection()
            return
        }
        log("UserViewModel", "deleteHistoryComics: 开始删除 ${comics.size} 条历史记录, ids=${comics.map { it.id }}")
        viewModelScope.launch {
            // Bind the whole batch to the session that started it. A mid-batch account switch
            // must stop instead of applying A's remaining ids under B's credentials.
            val session = userManager.currentSessionSnapshot()
            if (session.accountId <= 0) {
                toastManager.showAsync("请先登录")
                clearHistorySelection()
                return@launch
            }
            // Selections captured under another account/generation must never submit here:
            // the dialog may still hold A's comics after the pager has already switched to B.
            val selectionSession = _historyEditState.value.session
            if (selectionSession == null || selectionSession != session) {
                log("UserViewModel", "deleteHistoryComics: 选择不属于当前会话，拒绝提交")
                toastManager.showAsync("会话已切换，未继续删除")
                clearHistorySelection()
                return@launch
            }
            var success = 0
            var fail = 0
            var cancelled = false
            val errors = mutableListOf<String>()
            for (comic in comics) {
                if (userManager.currentSessionSnapshot() != session) {
                    cancelled = true
                    log("UserViewModel", "deleteHistoryComics: 会话已切换，中止剩余删除")
                    break
                }
                val sourceIds = historySourceIds[comic.id] ?: setOf(comic.id)
                var deleted = true
                for (sourceId in sourceIds) {
                    if (userManager.currentSessionSnapshot() != session) {
                        cancelled = true
                        deleted = false
                        log("UserViewModel", "deleteHistoryComics: 会话已切换，中止剩余删除")
                        break
                    }
                    log("UserViewModel", "deleteHistoryComics: 正在删除 comic.id=$sourceId")
                    val result = userManager.withBoundRemoteSession(session.accountId, session.generation) {
                        userRepository.deleteHistoryComic(sourceId)
                    }
                    when {
                        result == null -> {
                            cancelled = true
                            deleted = false
                            log("UserViewModel", "deleteHistoryComics: 会话失效，中止剩余删除")
                            break
                        }
                        result is NetWorkResult.Error -> {
                            logError(
                                "UserViewModel",
                                "deleteHistoryComics: 删除 comic.id=$sourceId 失败: ${result.message}"
                            )
                            errors += result.message
                            deleted = false
                            break
                        }
                        result is NetWorkResult.Success -> Unit
                    }
                }
                if (cancelled) break
                if (deleted) success++ else fail++
            }
            log("UserViewModel", "deleteHistoryComics: 完成, 成功=$success, 失败=$fail, cancelled=$cancelled")
            val message = when {
                cancelled && success == 0 && fail == 0 -> "会话已切换，未继续删除"
                cancelled -> "会话已切换，已停止剩余删除（成功 $success 条）"
                fail == 0 -> "已删除 $success 条历史记录"
                success == 0 -> errors.firstOrNull() ?: "删除失败"
                else -> "成功 $success 条，失败 $fail 条：${errors.firstOrNull().orEmpty()}"
            }
            toastManager.showAsync(message)
            if (success > 0) {
                com.par9uet.jm.core.AppHaptics.deleteMulti()
                // 删除后重拉首页，顺序与远端保持一致
                refreshHistory()
            }
            clearHistorySelection()
        }
    }

    fun cacheHistoryComics(comics: List<Comic>) {
        if (comics.isEmpty()) return
        // Same ownership rule as delete: a stale selection must not enqueue work.
        val session = userManager.currentSessionSnapshot()
        val selectionSession = _historyEditState.value.session
        if (session.accountId <= 0 || selectionSession == null || selectionSession != session) {
            clearHistorySelection()
            return
        }
        // 历史卡片已归位到合集；下载仍按服务端/本机的章节条目提交。
        val downloads = if (localMode.isLocalMode) {
            comics.flatMap { comic ->
                readHistoryManager.readChapterIds(comic.id)
                    .ifEmpty { setOf(comic.id) }
                    .map { chapterId -> Comic.create(chapterId, comic.name, comic.authorList) }
            }
        } else {
            comics.flatMap { comic -> historySourceComics[comic.id] ?: listOf(comic) }
        }.distinctBy(Comic::id)
        downloadManager.downloadComics(downloads)
        clearHistorySelection()
    }

    /**
     * Recreated whenever the session identity changes so account B never reuses A's
     * cached pages or userId. flatMapLatest + inner cachedIn keeps one active pager per session;
     * outer stateIn(Eagerly) retains that generation's cache across UI re-subscribe.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val historyCommentPager = combine(userManager.sessionState, localMode.isLocalModeFlow) { snapshot, isLocal ->
        snapshot to isLocal
    }.flatMapLatest { (snapshot, isLocal) ->
            if (isLocal) return@flatMapLatest flowOf(androidx.paging.PagingData.empty())
            Pager(
                config = remotePagingConfig,
                pagingSourceFactory = {
                    CommentPagingSource { page -> userRepository.getHistoryCommentList(page, snapshot.accountId) }
                }
            ).flow.cachedIn(viewModelScope)
        }.combine(contentPreferences.blockedCommentKeywords) { pages, keywords ->
            pages.filterBlockedComments(keywords)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = androidx.paging.PagingData.empty(),
        )

    val signInSession = userManager.sessionState
    private var signOwner: UserSessionSnapshot? = null
    private var signJob: Job? = null
    private val _signDataState = MutableStateFlow(CommonUIState<SignInData>(isLoading = true))
    val signDataState = _signDataState.asStateFlow()
    private val _submittingSignIn = MutableStateFlow(false)
    val submittingSignIn = _submittingSignIn.asStateFlow()

    internal fun onSignInEvent(submit: Boolean): AccountAccess {
        val access = accountAccess()
        val owner = userManager.currentSessionSnapshot()
        if (owner != signOwner || access != AccountAccess.OPEN) {
            signJob?.cancel()
            signOwner = owner
            _signDataState.value = CommonUIState(isLoading = true)
            _submittingSignIn.value = false
        }
        if (access != AccountAccess.OPEN || signJob?.isActive == true) return access

        val status = _signDataState.value.data
        signJob = viewModelScope.launch {
            if (!isCurrentSignSession(owner)) return@launch
            if (submit && status != null) {
                _submittingSignIn.value = true
                val result = userRepository.signIn(owner.accountId, status.dailyId)
                if (!isCurrentSignSession(owner)) return@launch
                _submittingSignIn.value = false
                when (result) {
                    is NetWorkResult.Error -> {
                        toastManager.showAsync(result.message)
                        return@launch
                    }
                    is NetWorkResult.Success -> toastManager.showAsync(result.data.message)
                }
            }
            _signDataState.value = CommonUIState(isLoading = true)
            val result = userRepository.getSignData(owner.accountId)
            if (!isCurrentSignSession(owner)) return@launch
            _signDataState.value = when (result) {
                is NetWorkResult.Error -> {
                    toastManager.showAsync(result.message)
                    CommonUIState(isError = true, errorMsg = result.message)
                }
                is NetWorkResult.Success -> CommonUIState(data = result.data)
            }
        }
        return access
    }

    private fun isCurrentSignSession(owner: UserSessionSnapshot) =
        owner == userManager.currentSessionSnapshot() && !localMode.isLocalMode &&
            authState.value == SessionReadiness.Authenticated
}

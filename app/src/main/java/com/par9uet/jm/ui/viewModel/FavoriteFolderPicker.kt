package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.AppHaptics
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.core.model.LOCAL_MODE_UNAVAILABLE_MESSAGE
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.model.FavoriteSessionSnapshot
import com.par9uet.jm.favorites.usecase.CollectFavorite
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val DEFAULT_FAVORITE_FOLDER = 0
private val defaultFolderChoice = mapOf(DEFAULT_FAVORITE_FOLDER to "默认")
private const val FAVORITE_FOLDER_TOAST_NAME_LIMIT = 22

internal data class FavoriteFolderPickerState(
    val comicId: Int,
    val session: FavoriteSessionSnapshot,
    val folders: Map<Int, String> = defaultFolderChoice,
    val isLoading: Boolean = true,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
)

/** Shared detail/reader flow. Each ViewModel owns its own picker and comic state. */
internal class FavoriteFolderPicker(
    private val scope: CoroutineScope,
    private val session: FavoriteSession,
    private val localMode: ConnectionModeStatus,
    private val loadChoices: LoadFavoriteFolderChoices,
    private val collectFavorite: CollectFavorite,
    private val moveFavorites: MoveFavorites,
    private val toastManager: ToastManager,
) {
    private val _state = MutableStateFlow<FavoriteFolderPickerState?>(null)
    val state = _state.asStateFlow()
    private var loadJob: Job? = null
    var isSubmitting = false
        private set

    init {
        scope.launch {
            session.sessionFlow.collect {
                val picker = _state.value ?: return@collect
                if (!session.isCurrent(picker.session)) dismiss(picker.comicId)
            }
        }
    }

    fun open(comicId: Int) {
        if (isSubmitting) return
        if (localMode.isLocalMode) {
            toastManager.showAsync(LOCAL_MODE_UNAVAILABLE_MESSAGE)
            return
        }
        val picker = FavoriteFolderPickerState(comicId, session.snapshot())
        if (_state.value == picker) return
        loadJob?.cancel()
        _state.value = picker
        loadJob = scope.launch {
            val result = try {
                loadChoices(picker.session)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                NetWorkResult.Error("加载收藏夹失败，请重试")
            }
            if (_state.value !== picker || !session.isCurrent(picker.session)) return@launch
            _state.value = when (result) {
                is NetWorkResult.Success -> picker.copy(isLoading = false, folders = defaultFolderChoice + result.data)
                is NetWorkResult.Error -> picker.copy(isLoading = false, errorMessage = result.message)
            }
        }
    }

    fun dismiss(comicId: Int) {
        if (_state.value?.comicId != comicId) return
        loadJob?.cancel()
        _state.value = null
    }

    fun choose(comic: Comic, folderId: Int, onSaved: () -> Unit) {
        val picker = _state.value?.takeIf { it.comicId == comic.id } ?: return
        val folderName = picker.folders[folderId] ?: return
        if (isSubmitting || !session.isCurrent(picker.session)) return

        // 默认是全部收藏的视图：已收藏的漫画本来就在其中，不能再调用普通收藏开关。
        val alreadyInDefaultFolder = folderId == DEFAULT_FAVORITE_FOLDER && comic.isCollect
        val moving = folderId != DEFAULT_FAVORITE_FOLDER && comic.isCollect
        isSubmitting = true
        loadJob?.cancel()
        val submitting = picker.copy(isLoading = false, isSubmitting = true)
        _state.value = submitting
        scope.launch {
            try {
                val result = when {
                    alreadyInDefaultFolder -> NetWorkResult.Success(Unit)
                    moving -> {
                        val batch = moveFavorites(picker.session, listOf(comic.id), folderId)
                        if (batch.succeeded > 0) NetWorkResult.Success(Unit)
                        else NetWorkResult.Error(batch.message ?: "移动到收藏夹失败，请重试")
                    }
                    else -> collectFavorite(picker.session, comic, folderId)
                }
                when (result) {
                    is NetWorkResult.Error -> toastManager.showAsync(result.message)
                    is NetWorkResult.Success -> session.withCurrentSession(picker.session) {
                        if (_state.value === submitting) dismiss(comic.id)
                        onSaved()
                        if (!alreadyInDefaultFolder) AppHaptics.success()
                        val name = favoriteFolderToastName(folderName)
                        toastManager.showAsync(when {
                            alreadyInDefaultFolder -> "已在默认收藏夹"
                            moving -> "已移动到「$name」"
                            else -> "已收藏到「$name」"
                        })
                    } ?: toastManager.showAsync("登录状态已变化，请重试")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                toastManager.showAsync(error.message ?: "收藏操作失败，请重试")
            } finally {
                isSubmitting = false
                if (_state.value === submitting) {
                    _state.value = submitting.copy(isSubmitting = false)
                    // If the first default attempt interrupted the folder read, restart on failure.
                    if (picker.isLoading) open(comic.id)
                }
            }
        }
    }
}

private fun favoriteFolderToastName(name: String): String {
    val singleLine = name.lineSequence().joinToString(" ")
    val count = singleLine.codePointCount(0, singleLine.length)
    if (count <= FAVORITE_FOLDER_TOAST_NAME_LIMIT) return singleLine
    return singleLine.take(singleLine.offsetByCodePoints(0, FAVORITE_FOLDER_TOAST_NAME_LIMIT)) + "…"
}

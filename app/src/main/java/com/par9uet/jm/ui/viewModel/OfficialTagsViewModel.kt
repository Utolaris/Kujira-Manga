package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.core.network.AuthenticatedSessionRequiredException
import com.par9uet.jm.repository.OfficialTagForm
import com.par9uet.jm.repository.OfficialTagRepository
import com.par9uet.jm.session.AccountRequestScope
import com.par9uet.jm.session.UserSessionSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal enum class TagSync { LOGIN, LOCAL, LOADING, FAILED, SYNCED, EDITING, SAVING, VERIFYING, UNKNOWN, DIFFERENT }

internal data class OfficialTagsState(
    val sync: TagSync = TagSync.LOADING,
    val form: OfficialTagForm? = null,
    val selected: Set<String> = emptySet(),
) {
    val editable get() = form?.editable == true && sync in setOf(TagSync.SYNCED, TagSync.EDITING, TagSync.DIFFERENT)
    val changed get() = form != null && selected != form.saved
    val options = (form?.options.orEmpty() + selected).distinct()
}

internal class OfficialTagsViewModel(
    private val repository: OfficialTagRepository,
    private val account: AccountRequestScope,
    private val mode: ConnectionModeStatus,
) : ViewModel() {
    private val _state = MutableStateFlow(OfficialTagsState())
    val state = _state.asStateFlow()
    private var owner = account.sessions.value
    private var request: Job? = null

    init {
        viewModelScope.launch {
            combine(account.sessions, mode.isLocalModeFlow) { session, local -> session to local }
                .collect { (session, local) ->
                    request?.cancel()
                    owner = session
                    _state.value = when {
                        session.accountId <= 0 -> OfficialTagsState(TagSync.LOGIN)
                        local -> OfficialTagsState(TagSync.LOCAL)
                        else -> OfficialTagsState()
                    }
                    if (session.accountId > 0 && !local) fetch()
                }
        }
    }

    fun toggle(tag: String) {
        val current = state.value
        if (!current.editable || tag !in current.options) return
        edit(if (tag in current.selected) current.selected - tag else current.selected + tag)
    }

    fun edit(tags: Set<String>) {
        val current = state.value
        if (!current.editable || !current.options.containsAll(tags)) return
        val sync = if (tags == current.form?.saved) TagSync.SYNCED else TagSync.EDITING
        _state.value = current.copy(selected = tags, sync = sync)
    }

    fun refresh() {
        if (request?.isActive == true || owner.accountId <= 0 || mode.isLocalMode) return
        fetch()
    }

    fun save() {
        val current = state.value
        if (current.editable && current.changed && request?.isActive != true) fetch(submit = true)
    }

    private fun fetch(submit: Boolean = false) {
        val session = owner
        if (session != account.sessions.value || mode.isLocalMode) return
        val before = state.value
        val verify = submit || before.sync == TagSync.UNKNOWN
        _state.value = before.copy(sync = when {
            submit -> TagSync.SAVING
            verify -> TagSync.VERIFYING
            else -> TagSync.LOADING
        })
        request = viewModelScope.launch {
            try {
                if (submit) {
                    try {
                        account.run(session) { repository.replace(before.selected) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (auth: AuthenticatedSessionRequiredException) {
                        throw auth
                    } catch (_: Exception) {
                        // A lost acknowledgement may hide a successful write. Never replay it.
                    }
                    if (!current(session)) return@launch
                    _state.value = before.copy(sync = TagSync.VERIFYING)
                }
                val form = account.run(session) { repository.read() }
                if (!current(session)) return@launch
                _state.value = if (verify && form.saved != before.selected) {
                    OfficialTagsState(TagSync.DIFFERENT, form, if (form.editable) before.selected else form.saved)
                } else {
                    OfficialTagsState(TagSync.SYNCED, form, form.saved)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AuthenticatedSessionRequiredException) {
                if (current(session)) _state.value = OfficialTagsState(TagSync.LOGIN)
            } catch (_: Exception) {
                if (current(session)) _state.value = if (verify) before.copy(sync = TagSync.UNKNOWN)
                    else OfficialTagsState(TagSync.FAILED)
            }
        }
    }

    private suspend fun current(session: UserSessionSnapshot) =
        session == account.sessions.value && !mode.isLocalMode && currentCoroutineContext().isActive
}

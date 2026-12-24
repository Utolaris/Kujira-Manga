package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.repository.OfficialTagForm
import com.par9uet.jm.repository.OfficialTagRepository
import com.par9uet.jm.session.AccountRequestScope
import com.par9uet.jm.session.UserSessionSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfficialTagsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private val account = object : AccountRequestScope {
        override val sessions = MutableStateFlow(UserSessionSnapshot(1, 1))
        override suspend fun <T> run(owner: UserSessionSnapshot, block: suspend () -> T): T {
            check(owner == sessions.value)
            return block()
        }
    }
    private val mode = object : ConnectionModeStatus {
        override val isLocalModeFlow = MutableStateFlow(false)
        override val isLocalMode get() = isLocalModeFlow.value
    }
    private val repository = object : OfficialTagRepository {
        var form = OfficialTagForm(listOf("A", "B", "旧标签"), setOf("旧标签"), 8, true)
        var failRead = false
        var reads = 0
        val writes = mutableListOf<Set<String>>()
        var commit: (Set<String>) -> Unit = { form = form.copy(saved = it) }
        override suspend fun read(): OfficialTagForm {
            reads++
            check(!failRead)
            return form
        }
        override suspend fun replace(tags: Set<String>) {
            writes += tags
            commit(tags)
        }
    }

    @Test fun confirmsOnlyAfterReadingBackAndPreservesOlderSelections() = runTest(dispatcher) {
        val vm = OfficialTagsViewModel(repository, account, mode)
        runCurrent()
        vm.toggle("A")
        assertEquals(TagSync.EDITING, vm.state.value.sync)
        vm.save()
        vm.save()
        runCurrent()
        assertEquals(listOf(setOf("旧标签", "A")), repository.writes)
        assertEquals(2, repository.reads)
        assertEquals(TagSync.SYNCED, vm.state.value.sync)
        vm.edit(emptySet())
        vm.save()
        runCurrent()
        assertEquals(emptySet<String>(), repository.writes.last())
        assertEquals(emptySet<String>(), vm.state.value.selected)
    }

    @Test fun lostReplyAndFailedVerificationOnlyRetryTheRead() = runTest(dispatcher) {
        val vm = OfficialTagsViewModel(repository, account, mode)
        runCurrent()
        repository.commit = { repository.form = repository.form.copy(saved = it); error("timeout") }
        repository.failRead = true
        vm.toggle("B")
        vm.save()
        runCurrent()
        assertEquals(TagSync.UNKNOWN, vm.state.value.sync)
        vm.save()
        repository.failRead = false
        vm.refresh()
        runCurrent()
        assertEquals(TagSync.SYNCED, vm.state.value.sync)
        assertEquals(1, repository.writes.size)
    }

    @Test fun ignoredWriteIsNotReportedAsSuccessAndCanBeReverted() = runTest(dispatcher) {
        val vm = OfficialTagsViewModel(repository, account, mode)
        runCurrent()
        repository.commit = {}
        vm.toggle("B")
        vm.save()
        runCurrent()
        assertEquals(TagSync.DIFFERENT, vm.state.value.sync)
        assertEquals(setOf("旧标签", "B"), vm.state.value.selected)
        vm.edit(repository.form.saved)
        assertEquals(TagSync.SYNCED, vm.state.value.sync)
    }

    @Test fun switchingAccountDropsDraftAndRespectsLocksAndOfflineMode() = runTest(dispatcher) {
        val vm = OfficialTagsViewModel(repository, account, mode)
        runCurrent()
        vm.toggle("A")
        repository.form = repository.form.copy(saved = setOf("B"), editable = false)
        account.sessions.value = UserSessionSnapshot(2, 2)
        vm.save()
        runCurrent()
        vm.toggle("A")
        vm.save()
        assertEquals(setOf("B"), vm.state.value.selected)
        assertEquals(0, repository.writes.size)
        mode.isLocalModeFlow.value = true
        runCurrent()
        assertEquals(TagSync.LOCAL, vm.state.value.sync)
        account.sessions.value = UserSessionSnapshot(0, 3)
        runCurrent()
        assertEquals(TagSync.LOGIN, vm.state.value.sync)
        assertEquals(2, repository.reads)
    }
}

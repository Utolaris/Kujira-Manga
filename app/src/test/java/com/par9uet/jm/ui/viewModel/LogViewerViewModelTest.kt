package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.diagnostics.LogOperations
import com.par9uet.jm.utils.LogEntry
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewerViewModelTest {
    private val main = StandardTestDispatcher()
    private val entry = LogEntry(0L, "test", "message", "D", 0)
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `sampling stops with the screen and export uses the fresh snapshot`() = runTest {
        var entries = emptyList<LogEntry>()
        var writes = 0
        val vm = LogViewerViewModel(LogOperations({ entries }, main) { snapshot ->
            assertEquals(listOf(entry), snapshot)
            writes++
            "/logs/test.json"
        })
        val observer = backgroundScope.launch { vm.logs.collect() }
        runCurrent()
        assertEquals(LogExportFeedback("暂无日志可导出", short = true), vm.export())
        entries = listOf(entry)
        assertTrue(vm.logs.value.isEmpty())
        assertEquals("已导出：/logs/test.json", vm.export()?.message)
        assertEquals(1, writes)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(entries, vm.logs.value)
        observer.cancel()
        runCurrent()
        entries = emptyList()
        advanceTimeBy(4_000)
        assertEquals(listOf(entry), vm.logs.value)
    }

    @Test
    fun `one export at a time and cancellation is not reported as a write failure`() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        var cancel = false
        val vm = LogViewerViewModel(LogOperations({ listOf(entry) }, io) {
            if (cancel) throw CancellationException()
            throw IOException("磁盘已满")
        })
        val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { vm.export() }
        assertTrue(vm.exporting.value)
        assertNull(vm.export())
        assertEquals("导出失败：磁盘已满", first.await()?.message)
        assertFalse(vm.exporting.value)
        cancel = true
        try {
            vm.export()
            fail("cancellation swallowed")
        } catch (_: CancellationException) {
            assertFalse(vm.exporting.value)
        }
    }
}

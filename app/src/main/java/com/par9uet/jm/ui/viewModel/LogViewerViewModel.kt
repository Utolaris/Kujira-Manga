package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.diagnostics.LogOperations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

internal data class LogExportFeedback(val message: String, val short: Boolean = false)

internal class LogViewerViewModel(private val operations: LogOperations) : ViewModel() {
    val logs = flow {
        while (true) {
            emit(operations.snapshot())
            delay(2_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), operations.snapshot())

    private val _exporting = MutableStateFlow(false)
    val exporting = _exporting.asStateFlow()

    suspend fun export(): LogExportFeedback? {
        if (!_exporting.compareAndSet(false, true)) return null
        return try {
            val path = operations.export()
            if (path == null) LogExportFeedback("暂无日志可导出", short = true)
            else LogExportFeedback("已导出：$path")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogExportFeedback("导出失败：${error.message ?: "未知错误"}")
        } finally {
            _exporting.value = false
        }
    }
}

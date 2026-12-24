package com.par9uet.jm.update

import com.par9uet.jm.core.ToastManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class AppUpdateDownloadManager(
    private val scope: CoroutineScope,
    private val toastManager: ToastManager,
    private val transfer: ApkTransfer,
    private val notify: (AppUpdateDownloadState) -> Unit,
) : AppUpdateDownloads {
    private val jobs = UpdateDownloadJobGate()
    private val _state = MutableStateFlow(AppUpdateDownloadState())
    override val state = _state.asStateFlow()

    @Synchronized
    override fun start(request: AppUpdateDownloadRequest) {
        if (request.downloadUrl.isBlank()) {
            toastManager.showAsync("未找到 APK 下载链接")
            return
        }
        jobs.cancel()
        transfer.interrupt()
        _state.value = AppUpdateDownloadState(
            status = AppUpdateDownloadStatus.Downloading,
            version = request.version,
            fileName = request.fileName,
            downloadUrl = request.downloadUrl
        )
        jobs.start(scope) { download(request) }
    }

    @Synchronized
    override fun pause() {
        jobs.paused = true
        _state.update {
            if (it.status == AppUpdateDownloadStatus.Downloading) {
                it.copy(status = AppUpdateDownloadStatus.Paused, speedBytesPerSecond = 0L)
            } else {
                it
            }
        }
    }

    @Synchronized
    override fun resume() {
        jobs.paused = false
        _state.update {
            if (it.status == AppUpdateDownloadStatus.Paused) {
                it.copy(status = AppUpdateDownloadStatus.Downloading)
            } else {
                it
            }
        }
    }

    @Synchronized
    override fun cancel() {
        jobs.cancel()
        transfer.interrupt()
        val fileName = _state.value.fileName
        jobs.afterWriter(scope) { transfer.discard(fileName) }
        _state.update { it.copy(status = AppUpdateDownloadStatus.Canceled, speedBytesPerSecond = 0L) }
        notify(_state.value)
    }

    @Synchronized
    override fun sendToBackground() {
        _state.update { it.copy(background = true) }
        notify(_state.value)
    }

    private suspend fun download(request: AppUpdateDownloadRequest) {
        val saved = try {
            transfer.download(request, jobs::awaitRunning, ::publishProgress)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            publishResult {
                it.copy(
                    status = AppUpdateDownloadStatus.Error,
                    speedBytesPerSecond = 0L,
                    errorMessage = error.message ?: "下载失败",
                )
            }
            return
        }
        publishResult {
            it.copy(
                status = AppUpdateDownloadStatus.Completed,
                downloadedBytes = saved.downloaded,
                totalBytes = saved.total,
                speedBytesPerSecond = 0L,
                savedPath = saved.path,
            )
        }
    }

    @Synchronized
    private fun publishProgress(downloaded: Long, total: Long, speed: Long) {
        if (jobs.canceled || jobs.paused) return
        _state.update {
            it.copy(downloadedBytes = downloaded, totalBytes = total, speedBytesPerSecond = speed)
        }
        if (_state.value.background) notify(_state.value)
    }

    @Synchronized
    private fun publishResult(update: (AppUpdateDownloadState) -> AppUpdateDownloadState) {
        if (jobs.canceled) return
        _state.update(update)
        notify(_state.value)
    }
}

internal class UpdateDownloadJobGate {
    @Volatile
    var canceled = false

    @Volatile
    var paused = false

    private val writerMutex = Mutex()
    private var activeJob: Job? = null

    fun start(scope: CoroutineScope, block: suspend () -> Unit) {
        canceled = true
        activeJob?.cancel()
        val job = scope.launch {
            writerMutex.withLock {
                canceled = false
                block()
            }
        }
        activeJob = job
    }

    fun cancel() {
        canceled = true
        paused = false
        activeJob?.cancel()
    }

    suspend fun awaitRunning() {
        currentCoroutineContext().ensureActive()
        while (paused) delay(250)
    }

    /** Queue explicit deletion behind the closing writer and ahead of a replacement download. */
    fun afterWriter(scope: CoroutineScope, block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writerMutex.withLock { block() }
        }
    }
}

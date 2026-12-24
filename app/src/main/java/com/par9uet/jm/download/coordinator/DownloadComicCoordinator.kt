package com.par9uet.jm.download.coordinator

import com.par9uet.jm.database.dao.DownloadComicDao
import com.par9uet.jm.database.model.DownloadComic
import com.par9uet.jm.database.model.DownloadStatus
import com.par9uet.jm.database.model.UpdateComicCover
import com.par9uet.jm.database.model.UpdateComicProgress
import com.par9uet.jm.database.model.UpdateComicStatus
import com.par9uet.jm.download.molecule.DownloadContentOperations
import com.par9uet.jm.image.cancellationExceptionOrNull
import com.par9uet.jm.storage.RemoteConfigPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class DownloadOutcome { SUCCESS, RETRY, FAILURE }

class DownloadComicCoordinator(
    private val downloadComicDao: DownloadComicDao,
    private val remoteConfigPreferences: RemoteConfigPreferences,
    private val content: DownloadContentOperations,
    private val feedback: DownloadFeedback,
) : DownloadExecutionControl {
    private val executionGate = Mutex()
    private val chapterExecutionGate = Mutex()
    private val running = mutableMapOf<Int, Job>()

    /** Do not let a new writer start until cancellation and the state/file mutation finish. */
    override suspend fun <T> withStoppedDownloads(comicIds: Collection<Int>, block: suspend () -> T): T =
        executionGate.withLock {
            val tasks = comicIds.mapNotNull { downloadComicDao.getById(it) }
            val jobs = synchronized(running) { comicIds.mapNotNull(running::get) }
            jobs.forEach { it.cancel() }
            jobs.joinAll()
            try {
                block()
            } finally {
                // Retry backoff has no running coroutine, but may still own a progress notice.
                withContext(NonCancellable) {
                    tasks.distinctBy { it.groupId.takeIf { id -> id != 0 } ?: it.id }.forEach { task ->
                        val groupId = task.groupId.takeIf { it != 0 } ?: task.id
                        val active = downloadComicDao.getByGroupId(groupId).any {
                            it.status == DownloadStatus.PENDING || it.status == DownloadStatus.DOWNLOADING
                        }
                        if (!active) {
                            feedback.stop(groupId)
                            feedback.cancel(groupId)
                        }
                    }
                }
            }
        }

    suspend fun <T> withIdleDownloads(block: suspend () -> T): T = executionGate.withLock {
        synchronized(running) { running.values.toList() }.joinAll()
        block()
    }

    /** Old persisted work targets a chapter. Queue wakeups with no pending rows need no foreground service. */
    suspend fun runWork(
        legacyComicId: Int?,
        batchId: String,
        batchTotal: Int,
        runAttemptCount: Int,
        promoteToForeground: suspend () -> Unit,
    ): DownloadOutcome {
        if (legacyComicId == null && executionGate.withLock { downloadComicDao.getAll().none { it.isRunnable() } }) {
            return DownloadOutcome.SUCCESS
        }
        promoteToForeground()
        return if (legacyComicId == null) downloadPendingQueue()
        else download(legacyComicId, batchId, batchTotal, runAttemptCount)
    }

    /**
     * 顺序执行所有待下载章节，确保同一时间仅有一个章节在下载。
     * 若某章节下载失败，会将其移至队列末尾，待其余章节下载完成后自动重试。
     */
    suspend fun downloadPendingQueue(
        retryDelayMs: Long = DEFAULT_QUEUE_RETRY_DELAY_MS,
    ): DownloadOutcome = chapterExecutionGate.withLock {
        val parentJob = currentCoroutineContext().job
        val deferredAttempts = LinkedHashMap<Int, Int>()
        val finishedByGroup = mutableMapOf<Int, MutableMap<Int, Boolean>>()
        var lastChapterFailed = false

        while (true) {
            currentCoroutineContext().ensureActive()
            val runnable = executionGate.withLock {
                downloadComicDao.getAll().filter { it.isRunnable() }
            }
            reportFinishedGroups(runnable, finishedByGroup)
            val next = pickNextQueuedChapter(runnable, deferredAttempts) ?: return@withLock DownloadOutcome.SUCCESS

            if (next.isDeferred && lastChapterFailed && retryDelayMs > 0L) {
                delay(retryDelayMs)
            }

            val (task, chapterJob) = executionGate.withLock {
                currentCoroutineContext().ensureActive()
                val latest = downloadComicDao.getById(next.task.id)
                if (latest == null || !latest.isRunnable()) {
                    deferredAttempts.remove(next.task.id)
                    null
                } else {
                    synchronized(running) {
                        if (running.containsKey(latest.id)) null
                        else {
                            val job = Job(parentJob)
                            running[latest.id] = job
                            latest to job
                        }
                    }
                }
            } ?: continue

            val coverOwnerId = downloadGroupId(task)
            try {
                // Pause/delete cancels and joins this job before mutating the row. The attempt
                // and its retry/error writes must all run inside the same job.
                withContext(chapterJob) {
                    when (downloadQueuedChapterAttempt(task, coverOwnerId)) {
                        ChapterAttemptOutcome.SUCCESS -> {
                            deferredAttempts.remove(task.id)
                            lastChapterFailed = false
                            finishedByGroup.getOrPut(coverOwnerId) { linkedMapOf() }[task.id] = true
                        }

                        ChapterAttemptOutcome.FAILED -> {
                            lastChapterFailed = true
                            val failureCount = (deferredAttempts.remove(task.id) ?: 0) + 1
                            val latest = downloadComicDao.getById(task.id)
                            currentCoroutineContext().ensureActive()
                            if (latest?.isRunnable() == true) {
                                if (shouldDeferFailedChapter(failureCount)) {
                                    downloadComicDao.updateStatus(UpdateComicStatus(task.id, DownloadStatus.PENDING))
                                    deferredAttempts[task.id] = failureCount
                                    feedback.stop(coverOwnerId)
                                } else {
                                    downloadComicDao.updateStatus(UpdateComicStatus(task.id, DownloadStatus.ERROR))
                                    finishedByGroup.getOrPut(coverOwnerId) { linkedMapOf() }[task.id] = false
                                    feedback.stop(coverOwnerId)
                                    cancelComicCacheNotificationIfIdle(task)
                                }
                            }
                        }

                        ChapterAttemptOutcome.SKIPPED -> {
                            deferredAttempts.remove(task.id)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    feedback.stop(coverOwnerId)
                    if (!parentJob.isActive) {
                        executionGate.withLock {
                            val latest = downloadComicDao.getById(task.id)
                            if (latest?.status == DownloadStatus.DOWNLOADING) {
                                downloadComicDao.updateStatus(
                                    UpdateComicStatus(task.id, DownloadStatus.PENDING)
                                )
                            }
                            feedback.cancel(coverOwnerId)
                        }
                    }
                }
                if (!parentJob.isActive) {
                    throw cancelled
                }
                // 仅当前章节被用户暂停或删除，移除其延迟重试记录并继续处理队列中剩余章节。
                deferredAttempts.remove(task.id)
                lastChapterFailed = false
            } finally {
                synchronized(running) {
                    if (running[task.id] === chapterJob) running.remove(task.id)
                }
                chapterJob.complete()
            }
        }
        DownloadOutcome.SUCCESS
    }

    suspend fun download(comicId: Int, batchId: String, batchTotal: Int, runAttemptCount: Int): DownloadOutcome {
        if (synchronized(running) { running.containsKey(comicId) }) {
            return DownloadOutcome.SUCCESS
        }
        return chapterExecutionGate.withLock {
            coroutineScope {
                val job = currentCoroutineContext().job
                val skipped = executionGate.withLock {
                    currentCoroutineContext().ensureActive()
                    val task = downloadComicDao.getById(comicId)
                    when {
                        comicId == -1 || task == null -> DownloadOutcome.FAILURE
                        task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.COMPLETE -> DownloadOutcome.SUCCESS
                        else -> synchronized(running) {
                            if (running.containsKey(comicId)) DownloadOutcome.SUCCESS
                            else { running[comicId] = job; null }
                        }
                    }
                }
                if (skipped != null) return@coroutineScope skipped
                try {
                    downloadAttempt(comicId, batchId, batchTotal, runAttemptCount)
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) {
                        downloadComicDao.getById(comicId)?.let { task ->
                            feedback.stop(task.groupId.takeIf { it != 0 } ?: task.id)
                            feedback.cancel(task.groupId.takeIf { it != 0 } ?: task.id)
                        }
                    }
                    throw cancelled
                } finally {
                    synchronized(running) { if (running[comicId] === job) running.remove(comicId) }
                }
            }
        }
    }

    private fun pickNextQueuedChapter(
        runnable: List<DownloadComic>,
        deferredAttempts: LinkedHashMap<Int, Int>,
    ): QueuedChapterSelection? {
        if (runnable.isEmpty()) {
            deferredAttempts.clear()
            return null
        }
        val runnableById = runnable.associateBy { it.id }
        deferredAttempts.keys.retainAll(runnableById.keys)

        val normalTask = runnable.asSequence()
            .filter { it.id !in deferredAttempts }
            .minWithOrNull(compareBy<DownloadComic> { it.createTime }.thenBy { it.id })
        if (normalTask != null) {
            return QueuedChapterSelection(normalTask, isDeferred = false)
        }
        val deferredId = deferredAttempts.keys.firstOrNull { it in runnableById } ?: return null
        return QueuedChapterSelection(runnableById.getValue(deferredId), isDeferred = true)
    }

    private suspend fun downloadQueuedChapterAttempt(
        initialTask: DownloadComic,
        coverOwnerId: Int,
    ): ChapterAttemptOutcome {
        return try {
            if (executeChapterDownload(initialTask.id, coverOwnerId)) {
                ChapterAttemptOutcome.SUCCESS
            } else {
                ChapterAttemptOutcome.SKIPPED
            }
        } catch (e: Exception) {
            e.cancellationExceptionOrNull()?.let { throw it }
            ChapterAttemptOutcome.FAILED
        }
    }

    private suspend fun downloadAttempt(comicId: Int, batchId: String, batchTotal: Int, runAttemptCount: Int): DownloadOutcome {
        if (comicId == -1) {
            return DownloadOutcome.FAILURE
        }

        val coverOwnerId = downloadComicDao.getById(comicId)?.let {
            it.groupId.takeIf { g -> g != 0 } ?: comicId
        } ?: comicId

        return try {
            val completed = executeChapterDownload(comicId, coverOwnerId)
            if (!completed) return DownloadOutcome.FAILURE
            feedback.report(batchId, batchTotal, comicId, success = true)
            DownloadOutcome.SUCCESS
        } catch (e: Exception) {
            e.cancellationExceptionOrNull()?.let { throw it }
            if (shouldRetryDownload(runAttemptCount)) {
                DownloadOutcome.RETRY
            } else {
                downloadComicDao.updateStatus(UpdateComicStatus(comicId, DownloadStatus.ERROR))
                feedback.stop(coverOwnerId)
                downloadComicDao.getById(comicId)?.let {
                    cancelComicCacheNotificationIfIdle(it)
                }
                feedback.report(batchId, batchTotal, comicId, success = false)
                DownloadOutcome.FAILURE
            }
        }
    }

    private suspend fun executeChapterDownload(comicId: Int, coverOwnerId: Int): Boolean {
        val downloadTask = downloadComicDao.getById(comicId) ?: return false
        downloadComicDao.updateStatus(UpdateComicStatus(comicId, DownloadStatus.DOWNLOADING))
        feedback.start(coverOwnerId)
        feedback.showProgress(
            downloadTask,
            resolveGroupProgress(downloadTask, downloadTask.progress)
        )

        val coverPath = content.downloadCover(downloadTask, coverOwnerId, remoteConfigPreferences.remoteImageHost.value)
        if (coverPath.isNotBlank()) {
            downloadComicDao.updateCover(UpdateComicCover(comicId, coverPath))
        }

        var maxProgress = downloadComicDao.getById(comicId)?.progress ?: 0f
        content.downloadPages(downloadTask) { nextProgress ->
            val progress = updateChapterProgressIfAdvanced(downloadTask, maxProgress, nextProgress)
            maxProgress = progress.chapterProgress
            feedback.showProgress(downloadTask, progress.groupProgress)
        }
        feedback.showProgress(downloadTask, updateChapterProgress(downloadTask, 1f))

        content.complete(downloadTask)
        feedback.stop(coverOwnerId)
        cancelComicCacheNotificationIfIdle(downloadTask)
        return true
    }

    private fun reportFinishedGroups(
        runnable: List<DownloadComic>,
        finishedByGroup: MutableMap<Int, MutableMap<Int, Boolean>>,
    ) {
        if (finishedByGroup.isEmpty()) return
        val activeGroups = runnable.mapTo(hashSetOf(), ::downloadGroupId)
        val iterator = finishedByGroup.iterator()
        while (iterator.hasNext()) {
            val (groupId, finished) = iterator.next()
            if (groupId in activeGroups) continue
            // Only completed attempts count: cached, paused and removed chapters never
            // submit a result for this run and must not hold the toast open.
            val batchId = if (finished.size > 1) "queue-$groupId" else ""
            finished.forEach { (id, success) -> feedback.report(batchId, finished.size, id, success) }
            iterator.remove()
        }
    }

    private fun downloadGroupId(task: DownloadComic): Int = task.groupId.takeIf { it != 0 } ?: task.id

    private fun DownloadComic.isRunnable(): Boolean =
        status == DownloadStatus.PENDING || status == DownloadStatus.DOWNLOADING

    private suspend fun updateChapterProgress(downloadTask: DownloadComic, progress: Float): Float {
        val chapterProgress = progress.coerceIn(0f, 1f)
        downloadComicDao.updateProgress(UpdateComicProgress(downloadTask.id, chapterProgress))
        return resolveGroupProgress(downloadTask, chapterProgress)
    }

    private suspend fun updateChapterProgressIfAdvanced(
        downloadTask: DownloadComic,
        currentMaxProgress: Float,
        nextProgress: Float
    ): DownloadProgress {
        val chapterProgress = advancedDownloadProgress(currentMaxProgress, nextProgress)
        if (chapterProgress > currentMaxProgress) {
            downloadComicDao.updateProgress(UpdateComicProgress(downloadTask.id, chapterProgress))
        }
        return DownloadProgress(
            chapterProgress = chapterProgress,
            groupProgress = resolveGroupProgress(downloadTask, chapterProgress)
        )
    }

    private suspend fun resolveGroupProgress(downloadTask: DownloadComic, currentProgress: Float): Float {
        val groupId = downloadTask.groupId.takeIf { it != 0 } ?: downloadTask.id
        val chapters = downloadComicDao.getByGroupId(groupId)
        return groupDownloadProgress(chapters, downloadTask.id, currentProgress)
    }

    private suspend fun cancelComicCacheNotificationIfIdle(downloadTask: DownloadComic) {
        val groupId = downloadTask.groupId.takeIf { it != 0 } ?: downloadTask.id
        val chapters = downloadComicDao.getByGroupId(groupId)
        val hasActiveTask = chapters.any {
            it.status == DownloadStatus.PENDING || it.status == DownloadStatus.DOWNLOADING
        }
        if (!hasActiveTask) {
            feedback.cancel(groupId)
        }
    }

    private enum class ChapterAttemptOutcome { SUCCESS, FAILED, SKIPPED }

    private data class QueuedChapterSelection(
        val task: DownloadComic,
        val isDeferred: Boolean,
    )

    private data class DownloadProgress(
        val chapterProgress: Float,
        val groupProgress: Float,
    )

    companion object {
        const val DEFAULT_QUEUE_RETRY_DELAY_MS = 2_000L
    }
}

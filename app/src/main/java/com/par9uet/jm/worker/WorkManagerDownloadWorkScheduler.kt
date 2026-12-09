package com.par9uet.jm.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.par9uet.jm.download.DownloadWorkScheduler
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class WorkManagerDownloadWorkScheduler(
    private val context: Context,
) : DownloadWorkScheduler {
    override fun enqueue(comicIds: Collection<Int>) {
        if (comicIds.isEmpty()) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadComicWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                DOWNLOAD_RETRY_BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .build()
        // 使用单一串行队列，保证同一时间仅有一个章节在下载；APPEND_OR_REPLACE 避免队列收尾时新任务漏触发。
        WorkManager.getInstance(context).enqueueUniqueWork(
            DOWNLOAD_QUEUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }

    override suspend fun cancel(comicIds: Collection<Int>) = withContext(Dispatchers.IO) {
        val workManager = WorkManager.getInstance(context)
        comicIds.distinct().forEach { comicId ->
            try {
                workManager.cancelUniqueWork(legacyWorkName(comicId))
                    .result.get(CANCEL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                // Fail the cancel: callers must not mutate DB while work may still be writing.
                throw IllegalStateException(
                    "取消缓存任务超时：${legacyWorkName(comicId)}",
                    e,
                )
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("cancel interrupted")
            }
        }
    }

    private fun legacyWorkName(comicId: Int) = "comic-download-$comicId"

    private companion object {
        const val DOWNLOAD_QUEUE_WORK_NAME = "comic-download-queue"
        const val DOWNLOAD_RETRY_BACKOFF_SECONDS = 30L
        const val CANCEL_TIMEOUT_SECONDS = 5L
    }
}

package com.par9uet.jm.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.par9uet.jm.download.coordinator.DownloadComicCoordinator
import com.par9uet.jm.download.coordinator.DownloadOutcome
import com.par9uet.jm.utils.COMIC_DOWNLOAD_FOREGROUND_NOTIFICATION_ID
import com.par9uet.jm.utils.comicDownloadForegroundNotification
import kotlinx.coroutines.CancellationException

class DownloadComicWorker(
    appContext: Context,
    params: WorkerParameters,
    private val coordinator: DownloadComicCoordinator,
) : CoroutineWorker(appContext, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo()

    override suspend fun doWork(): Result {
        val legacyComicId = inputData.getInt("comicId", -1)
        if (legacyComicId == -1 && !coordinator.hasRunnableDownloads()) {
            return Result.success()
        }

        promoteToForeground()

        val outcome = if (legacyComicId != -1) {
            coordinator.download(
                comicId = legacyComicId,
                batchId = inputData.getString("batchId").orEmpty(),
                batchTotal = inputData.getInt("batchTotal", 1),
                runAttemptCount = runAttemptCount,
            )
        } else {
            coordinator.downloadPendingQueue()
        }

        return when (outcome) {
            DownloadOutcome.SUCCESS -> Result.success()
            DownloadOutcome.RETRY -> Result.retry()
            DownloadOutcome.FAILURE -> Result.failure()
        }
    }

    private suspend fun promoteToForeground() {
        try {
            setForeground(createForegroundInfo())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Android 12+ 在极端后台拉起场景下可能拒绝提升为前台服务，此时继续执行以免中断下载流程。
        }
    }

    private fun createForegroundInfo(): ForegroundInfo = ForegroundInfo(
        COMIC_DOWNLOAD_FOREGROUND_NOTIFICATION_ID,
        comicDownloadForegroundNotification(applicationContext),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )
}

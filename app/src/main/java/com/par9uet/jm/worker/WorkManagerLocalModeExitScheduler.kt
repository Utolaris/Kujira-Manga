package com.par9uet.jm.worker

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.par9uet.jm.core.model.LocalModeExitScheduler
import kotlinx.coroutines.CancellationException

internal class WorkManagerLocalModeExitScheduler(context: Context) : LocalModeExitScheduler {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun request(accountId: Int): Boolean {
        return try {
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LocalModeExitWorker>()
                    .setInputData(workDataOf(LocalModeExitWorker.ACCOUNT_ID to accountId))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val UNIQUE_WORK_NAME = "local-mode-exit"
    }
}

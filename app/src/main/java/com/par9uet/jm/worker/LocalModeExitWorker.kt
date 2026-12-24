package com.par9uet.jm.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.par9uet.jm.session.LocalModeCoordinator
import com.par9uet.jm.session.LocalModeExitOutcome
import com.par9uet.jm.utils.LOCAL_MODE_SYNC_NOTIFICATION_ID
import com.par9uet.jm.utils.localModeSyncNotification
import com.par9uet.jm.utils.showLocalModeSyncResultNotification

/** Persists the confirmed exit beyond the settings screen and keeps Android foreground service active. */
class LocalModeExitWorker(
    appContext: Context,
    params: WorkerParameters,
    private val coordinator: LocalModeCoordinator,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val outcome = coordinator.exitLocalModeForAccount(inputData.getInt(ACCOUNT_ID, 0)) { stage ->
            setForeground(foreground(stage))
        }
        return when (outcome) {
            LocalModeExitOutcome.COMPLETED -> {
                showLocalModeSyncResultNotification(applicationContext, success = true)
                Result.success()
            }
            LocalModeExitOutcome.FAILED -> {
                showLocalModeSyncResultNotification(applicationContext, success = false)
                Result.failure()
            }
            LocalModeExitOutcome.ACCOUNT_CHANGED -> Result.failure()
        }
    }

    private fun foreground(stage: String) = ForegroundInfo(
        LOCAL_MODE_SYNC_NOTIFICATION_ID,
        localModeSyncNotification(applicationContext, stage),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    companion object {
        const val ACCOUNT_ID = "account_id"
    }
}

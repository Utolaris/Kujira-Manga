package com.par9uet.jm.update

import android.content.Context
import com.par9uet.jm.utils.APP_UPDATE_NOTIFICATION_ID
import com.par9uet.jm.utils.cancelProgressNotification
import com.par9uet.jm.utils.formatBytes
import com.par9uet.jm.utils.showProgressNotification
import com.par9uet.jm.utils.showUpdateDownloadedNotification
import kotlin.math.roundToInt

internal class UpdateNotifications(private val context: Context) {
    fun show(state: AppUpdateDownloadState) {
        when (state.status) {
            AppUpdateDownloadStatus.Downloading, AppUpdateDownloadStatus.Paused -> {
                val percent = (state.progress * 100).roundToInt()
                showProgressNotification(
                    context = context,
                    notificationId = APP_UPDATE_NOTIFICATION_ID,
                    title = "正在下载更新 ${state.version}",
                    text = "$percent% · ${formatBytes(state.speedBytesPerSecond)}/s",
                    progressPercent = percent,
                )
            }
            AppUpdateDownloadStatus.Completed -> {
                cancelProgressNotification(context, APP_UPDATE_NOTIFICATION_ID)
                showUpdateDownloadedNotification(context, state.version, state.savedPath)
            }
            AppUpdateDownloadStatus.Canceled, AppUpdateDownloadStatus.Error ->
                cancelProgressNotification(context, APP_UPDATE_NOTIFICATION_ID)
            AppUpdateDownloadStatus.Idle -> Unit
        }
    }
}

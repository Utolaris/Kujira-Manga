package com.par9uet.jm.update

import kotlinx.coroutines.flow.StateFlow

enum class AppUpdateDownloadStatus {
    Idle,
    Downloading,
    Paused,
    Completed,
    Canceled,
    Error
}

data class AppUpdateDownloadState(
    val status: AppUpdateDownloadStatus = AppUpdateDownloadStatus.Idle,
    val version: String = "",
    val fileName: String = "",
    val downloadUrl: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSecond: Long = 0L,
    val background: Boolean = false,
    val errorMessage: String = "",
    val savedPath: String = ""
) {
    val progress: Float
        get() = if (totalBytes > 0L) downloadedBytes.toFloat() / totalBytes else 0f
}

interface AppUpdateDownloads {
    val state: StateFlow<AppUpdateDownloadState>
    fun start(request: AppUpdateDownloadRequest)
    fun pause()
    fun resume()
    fun cancel()
    fun sendToBackground()
}

interface AppUpdateInstaller {
    fun isAvailable(savedPath: String): Boolean
    fun install(savedPath: String)
}

data class AppUpdateDownloadRequest(
    val version: String,
    val fileName: String,
    val downloadUrl: String
)

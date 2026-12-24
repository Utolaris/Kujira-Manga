package com.par9uet.jm.update

import android.content.Context
import com.par9uet.jm.cache.getCommonCacheDir
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.network.applyAppHttpDefaults
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class SavedApk(val path: String, val downloaded: Long, val total: Long)

/** One writer, owned by the update coordinator. Only this adapter touches HTTP and APK files. */
internal class ApkTransfer(
    private val directory: () -> File,
    private val client: OkHttpClient,
) {
    constructor(context: Context, dns: DohManager, pool: ConnectionPool) : this(
        directory = { File(getCommonCacheDir(context), "updates") },
        // APK 大包给更长 callTimeout；readTimeout 负责卡死检测。
        client = OkHttpClient.Builder()
            .applyAppHttpDefaults(dns, pool, connectSeconds = 15, readSeconds = 60, writeSeconds = 30, callSeconds = 600)
            .build(),
    )

    private val activeCall = AtomicReference<Call?>(null)

    private fun target(fileName: String) = File(directory(), safeUpdateFileName(fileName))

    fun interrupt() {
        activeCall.getAndSet(null)?.cancel()
    }

    suspend fun discard(fileName: String) = withContext(Dispatchers.IO) {
        target(fileName).takeIf { it.isFile }?.delete()
    }

    suspend fun download(
        request: AppUpdateDownloadRequest,
        awaitRunning: suspend () -> Unit,
        onProgress: (downloaded: Long, total: Long, bytesPerSecond: Long) -> Unit,
    ): SavedApk = withContext(Dispatchers.IO) {
        val file = target(request.fileName)
        file.parentFile?.mkdirs()
        val existing = if (file.isFile && file.length() > 0L) file.length() else 0L
        val requestBuilder = Request.Builder()
            .url(request.downloadUrl)
            .header("User-Agent", "kujira-manga-android")
        if (existing > 0L) {
            requestBuilder.header("Range", "bytes=$existing-")
        }
        val call = client.newCall(requestBuilder.build())
        activeCall.set(call)
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (response.code == 416) {
                    file.delete()
                    throw IllegalStateException("断点无效，已清除后请重试")
                }
                if (!response.isSuccessful) {
                    error("下载失败：HTTP ${response.code}")
                }
                val body = response.body
                val isPartial = response.code == 206
                if (!isPartial && existing > 0L) {
                    // 服务器不支持 Range，从头下载。
                    file.delete()
                }
                val resumeFrom = if (isPartial) existing else 0L
                val totalBytes = if (isPartial) {
                    body.contentLength().takeIf { it > 0L }?.plus(resumeFrom) ?: 0L
                } else {
                    body.contentLength().takeIf { it > 0L } ?: 0L
                }
                var downloaded = resumeFrom
                var windowBytes = 0L
                var lastTick = System.currentTimeMillis()
                body.byteStream().use { input ->
                    FileOutputStream(file, resumeFrom > 0L).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            awaitRunning()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            windowBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastTick >= 500L) {
                                val speed = (windowBytes * 1000f / (now - lastTick)).roundToInt().toLong()
                                onProgress(downloaded, totalBytes, speed)
                                windowBytes = 0L
                                lastTick = now
                            }
                        }
                    }
                }
                SavedApk(file.absolutePath, downloaded, totalBytes)
            }
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }
}

internal fun safeUpdateFileName(name: String): String {
    return name.substringAfterLast('/').substringAfterLast('\\')
        .replace("..", "_")
        .ifBlank { "update.apk" }
}

package com.par9uet.jm.reader

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.network.TrafficPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class ReaderBackgroundPreempted : Exception("后台图片请求让出网络槽位")

internal data class ReaderRemoteAttempt(
    val file: File,
)

internal interface ReaderRemoteObserver {
    fun onRequestStarted(url: String, call: Call) = Unit
    fun onResponseHeaders(
        url: String,
        elapsedMillis: Long,
        httpCode: Int,
    ) = Unit
}

/** Each GET owns one network permit until its response body closes. */
internal class ReaderRemoteFetcher(
    private val client: OkHttpClient,
    private val createTemporary: suspend () -> File,
    private val discardTemporary: (File) -> Unit,
    private val validateTemporary: (File) -> Unit,
    private val maxSourceBytes: Long,
    private val readChunkBytes: Int,
    private val observer: ReaderRemoteObserver = object : ReaderRemoteObserver {},
    private val clockMillis: () -> Long = {
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    },
) {
    suspend fun fetch(
        url: String,
        acquirePermit: suspend () -> ReaderNetworkPermit,
        shouldPreempt: () -> Boolean,
    ): Result<ReaderRemoteAttempt> {
        val opened = openCandidate(url, acquirePermit, shouldPreempt)
        return readOpened(opened.getOrElse { return Result.failure(it) }, shouldPreempt)
    }

    private suspend fun openCandidate(
        url: String,
        acquirePermit: suspend () -> ReaderNetworkPermit,
        shouldPreempt: () -> Boolean,
    ): Result<ReaderOpenedRemote> {
        var permit: ReaderNetworkPermit? = null
        var call: Call? = null
        var response: Response? = null
        return try {
            permit = acquirePermit()
            if (shouldPreempt()) throw ReaderBackgroundPreempted()
            val startedAt = clockMillis()
            call = client.newCall(imageRequest(url, permit.foreground))
            response = awaitResponse(call, shouldPreempt) {
                observer.onRequestStarted(url, call)
            }
            val headersMillis = (clockMillis() - startedAt).coerceAtLeast(0L)
            observer.onResponseHeaders(url, headersMillis, response.code)
            if (!response.isSuccessful) {
                throw ReaderImageException("HTTP ${response.code}", httpCode = response.code)
            }
            val body = response.body
            val contentLength = body.contentLength()
            if (contentLength == 0L) throw ReaderImageException("图片响应为空")
            if (contentLength > maxSourceBytes) {
                throw ReaderImageException("图片过大")
            }
            val opened = ReaderOpenedRemote(
                call = call,
                response = response,
                permit = permit,
            )
            response = null
            permit = null
            Result.success(opened)
        } catch (error: CancellationException) {
            call?.cancel()
            throw error
        } catch (error: ReaderBackgroundPreempted) {
            call?.cancel()
            throw error
        } catch (error: OutOfMemoryError) {
            call?.cancel()
            throw error
        } catch (error: Throwable) {
            call?.cancel()
            Result.failure(error)
        } finally {
            response?.close()
            permit?.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitResponse(
        call: Call,
        shouldPreempt: () -> Boolean,
        onEnqueued: () -> Unit,
    ): Response {
        val completed = CompletableDeferred<Response>()
        var delivered = false
        try {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    completed.completeExceptionally(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!completed.complete(response)) response.close()
                }
            })
            onEnqueued()
            val deadlineMillis = clockMillis() + HEADER_TIMEOUT_MILLIS
            while (true) {
                if (shouldPreempt()) throw ReaderBackgroundPreempted()
                val remaining = deadlineMillis - clockMillis()
                if (remaining <= 0L) {
                    throw java.net.SocketTimeoutException("响应头超时 (${HEADER_TIMEOUT_MILLIS}ms)")
                }
                val response = withTimeoutOrNull(minOf(PREEMPT_POLL_MILLIS, remaining)) { completed.await() }
                if (response != null) {
                    delivered = true
                    return response
                }
            }
        } finally {
            if (!delivered) {
                call.cancel()
                completed.cancel()
                // The callback may have won complete() just before the waiter was cancelled.
                if (!completed.isCancelled) completed.getCompleted().close()
            }
        }
    }

    private suspend fun readOpened(
        opened: ReaderOpenedRemote,
        shouldPreempt: () -> Boolean,
    ): Result<ReaderRemoteAttempt> {
        val temporary = try {
            createTemporary()
        } catch (error: CancellationException) {
            opened.cancelAndClose()
            throw error
        } catch (error: OutOfMemoryError) {
            opened.cancelAndClose()
            throw error
        } catch (error: Throwable) {
            opened.close()
            return Result.failure(error)
        }
        val preempted = AtomicBoolean(false)
        return try {
            coroutineScope {
                val preemptionWatcher = launch {
                    while (isActive) {
                        if (shouldPreempt()) {
                            preempted.set(true)
                            opened.call.cancel()
                            break
                        }
                        delay(PREEMPT_POLL_MILLIS)
                    }
                }
                try {
                    writeResponseBody(opened, temporary, shouldPreempt, preempted)
                } finally {
                    preemptionWatcher.cancelAndJoin()
                }
            }
            validateTemporary(temporary)
            Result.success(ReaderRemoteAttempt(temporary))
        } catch (error: CancellationException) {
            opened.call.cancel()
            discardTemporary(temporary)
            throw error
        } catch (error: ReaderBackgroundPreempted) {
            opened.call.cancel()
            discardTemporary(temporary)
            throw error
        } catch (error: OutOfMemoryError) {
            opened.call.cancel()
            discardTemporary(temporary)
            throw error
        } catch (error: Throwable) {
            opened.call.cancel()
            discardTemporary(temporary)
            if (preempted.get()) {
                throw ReaderBackgroundPreempted()
            }
            Result.failure(error)
        } finally {
            opened.close()
        }
    }

    private suspend fun writeResponseBody(
        opened: ReaderOpenedRemote,
        target: File,
        shouldPreempt: () -> Boolean,
        preempted: AtomicBoolean,
    ) {
        val buffer = ByteArray(readChunkBytes)
        var total = 0L
        val body = opened.response.body
        FileOutputStream(target).use { output ->
            body.byteStream().use { input ->
                while (true) {
                    if (shouldPreempt()) {
                        preempted.set(true)
                        opened.call.cancel()
                        throw ReaderBackgroundPreempted()
                    }
                    val read = runInterruptible(Dispatchers.IO) { input.read(buffer) }
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > maxSourceBytes) throw ReaderImageException("图片过大")
                    output.write(buffer, 0, read)
                }
            }
        }
        if (total == 0L) throw ReaderImageException("图片响应为空")
    }

    private fun imageRequest(url: String, foreground: Boolean): Request = Request.Builder()
        .tag(TrafficPriority::class.java, if (foreground) TrafficPriority.INTERACTIVE else TrafficPriority.BACKGROUND)
        .url(url)
        .get()
        .header("Accept", "image/webp,image/*,*/*;q=0.8")
        .header("User-Agent", DeviceWebViewUserAgent.currentOrChromeFallback())
        .build()

    private class ReaderOpenedRemote(
        val call: Call,
        val response: Response,
        private val permit: ReaderNetworkPermit,
    ) {
        private val closed = AtomicBoolean(false)

        fun cancelAndClose() {
            call.cancel()
            close()
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                response.close()
            } finally {
                permit.close()
            }
        }
    }

    private companion object {
        private const val PREEMPT_POLL_MILLIS = 12L
        private const val HEADER_TIMEOUT_MILLIS = 8_000L
    }
}

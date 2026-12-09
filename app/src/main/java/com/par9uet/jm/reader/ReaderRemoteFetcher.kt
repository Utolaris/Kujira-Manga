package com.par9uet.jm.reader

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import com.par9uet.jm.network.DeviceWebViewUserAgent
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class ReaderBackgroundPreempted : Exception("后台图片请求让出网络槽位")

internal data class ReaderRemoteAttempt(
    val file: File,
)

internal enum class ReaderRemoteCandidate {
    SINGLE,
    PRIMARY,
    SECONDARY,
}

internal interface ReaderRemoteObserver {
    fun onRequestStarted(url: String, candidate: ReaderRemoteCandidate, call: Call) = Unit
    fun onResponseHeaders(
        url: String,
        candidate: ReaderRemoteCandidate,
        elapsedMillis: Long,
        httpCode: Int,
    ) = Unit
    fun onRequestFailed(
        url: String,
        candidate: ReaderRemoteCandidate,
        error: Throwable? = null,
    ) = Unit
    fun onHedgeSecondaryStarted() = Unit
    fun onHedgeLoserCanceled() = Unit
}

/**
 * Opens hedged candidates only through response headers. The winner alone gets a temporary file
 * and reads a response body; every opened response owns its network permit until closed.
 */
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
    ): Result<ReaderRemoteAttempt> = fetchCandidate(
        url = url,
        candidate = ReaderRemoteCandidate.SINGLE,
        acquirePermit = acquirePermit,
        shouldPreempt = shouldPreempt,
    )

    suspend fun fetchHedged(
        primaryUrl: String,
        secondaryUrl: String,
        delayMillis: Long,
        acquirePermit: suspend () -> ReaderNetworkPermit,
        shouldPreempt: () -> Boolean,
    ): ReaderRemoteAttempt = supervisorScope {
        val primary = async(start = CoroutineStart.DEFAULT) {
            openCandidate(
                url = primaryUrl,
                candidate = ReaderRemoteCandidate.PRIMARY,
                acquirePermit = acquirePermit,
                shouldPreempt = shouldPreempt,
            )
        }
        val earlyPrimary = if (delayMillis > 0L) {
            withTimeoutOrNull(delayMillis) { primary.await() }
        } else {
            null
        }
        if (earlyPrimary != null) {
            earlyPrimary.getOrNull()?.let { opened ->
                val primaryResult = readOpened(opened, shouldPreempt)
                primaryResult.getOrNull()?.let { winner ->
                    return@supervisorScope winner
                }
                val secondary = fetchCandidate(
                    url = secondaryUrl,
                    candidate = ReaderRemoteCandidate.SECONDARY,
                    acquirePermit = acquirePermit,
                    shouldPreempt = shouldPreempt,
                )
                secondary.getOrNull()?.let { winner ->
                    return@supervisorScope winner
                }
                throw secondary.exceptionOrNull()
                    ?: primaryResult.exceptionOrNull()
                    ?: ReaderImageException("CDN 请求失败")
            }
            val secondary = fetchCandidate(
                url = secondaryUrl,
                candidate = ReaderRemoteCandidate.SECONDARY,
                acquirePermit = acquirePermit,
                shouldPreempt = shouldPreempt,
            )
            secondary.getOrNull()?.let { winner ->
                return@supervisorScope winner
            }
            throw secondary.exceptionOrNull()
                ?: earlyPrimary.exceptionOrNull()
                ?: ReaderImageException("CDN 请求失败")
        }

        val secondary = async(start = CoroutineStart.DEFAULT) {
            openCandidate(
                url = secondaryUrl,
                candidate = ReaderRemoteCandidate.SECONDARY,
                acquirePermit = acquirePermit,
                shouldPreempt = shouldPreempt,
            )
        }
        val first = select<OpenedSelection> {
            primary.onAwait { OpenedSelection(it, url = primaryUrl, candidate = ReaderRemoteCandidate.PRIMARY, other = secondary, otherUrl = secondaryUrl, otherCandidate = ReaderRemoteCandidate.SECONDARY) }
            secondary.onAwait { OpenedSelection(it, url = secondaryUrl, candidate = ReaderRemoteCandidate.SECONDARY, other = primary, otherUrl = primaryUrl, otherCandidate = ReaderRemoteCandidate.PRIMARY) }
        }
        first.result.getOrNull()?.let { opened ->
            cancelOpenedLoser(first.other)
            val bodyResult = readOpened(opened, shouldPreempt)
            bodyResult.getOrNull()?.let { winner ->
                return@supervisorScope winner
            }
            val fallback = fetchCandidate(
                url = first.otherUrl,
                candidate = first.otherCandidate,
                acquirePermit = acquirePermit,
                shouldPreempt = shouldPreempt,
            )
            fallback.getOrNull()?.let { winner ->
                return@supervisorScope winner
            }
            throw fallback.exceptionOrNull()
                ?: bodyResult.exceptionOrNull()
                ?: ReaderImageException("CDN 请求失败")
        }

        val secondResult = first.other.await()
        secondResult.getOrNull()?.let { opened ->
            val winner = readOpened(opened, shouldPreempt).getOrThrow()
            return@supervisorScope winner
        }
        throw secondResult.exceptionOrNull()
            ?: first.result.exceptionOrNull()
            ?: ReaderImageException("CDN 请求失败")
    }

    private suspend fun fetchCandidate(
        url: String,
        candidate: ReaderRemoteCandidate,
        acquirePermit: suspend () -> ReaderNetworkPermit,
        shouldPreempt: () -> Boolean,
    ): Result<ReaderRemoteAttempt> {
        val opened = openCandidate(url, candidate, acquirePermit, shouldPreempt)
        return opened.getOrNull()?.let { readOpened(it, shouldPreempt) } ?: Result.failure(
            opened.exceptionOrNull() ?: ReaderImageException("CDN 请求失败"),
        )
    }

    private suspend fun openCandidate(
        url: String,
        candidate: ReaderRemoteCandidate,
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
            call = client.newCall(imageRequest(url))
            response = awaitResponse(call, shouldPreempt) {
                observer.onRequestStarted(url, candidate, call)
                if (candidate == ReaderRemoteCandidate.SECONDARY) {
                    observer.onHedgeSecondaryStarted()
                }
            }
            val headersMillis = (clockMillis() - startedAt).coerceAtLeast(0L)
            observer.onResponseHeaders(url, candidate, headersMillis, response.code)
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
                url = url,
                candidate = candidate,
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
            observer.onRequestFailed(
                url,
                candidate,
                error,
            )
            Result.failure(error)
        } finally {
            response?.close()
            permit?.close()
        }
    }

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
            observer.onRequestFailed(
                opened.url,
                opened.candidate,
                error,
            )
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
            observer.onRequestFailed(
                opened.url,
                opened.candidate,
                error,
            )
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

    private suspend fun cancelOpenedLoser(
        loser: Deferred<Result<ReaderOpenedRemote>>,
    ) {
        val wasActive = !loser.isCompleted
        loser.cancel()
        val discarded = try {
            loser.await().getOrNull()
        } catch (error: CancellationException) {
            if (!currentCoroutineContext().isActive) throw error
            null
        }
        discarded?.cancelAndClose()
        if (wasActive || discarded != null) observer.onHedgeLoserCanceled()
    }

    private fun imageRequest(url: String): Request = Request.Builder()
        .url(url)
        .get()
        .header("Accept", "image/webp,image/*,*/*;q=0.8")
        .header("X-Requested-With", "com.JMComic3.app")
        .header("User-Agent", DeviceWebViewUserAgent.currentOrChromeFallback())
        .build()

    private data class OpenedSelection(
        val result: Result<ReaderOpenedRemote>,
        val url: String,
        val candidate: ReaderRemoteCandidate,
        val other: Deferred<Result<ReaderOpenedRemote>>,
        val otherUrl: String,
        val otherCandidate: ReaderRemoteCandidate,
    )

    private class ReaderOpenedRemote(
        val url: String,
        val candidate: ReaderRemoteCandidate,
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
            response.close()
            permit.close()
        }
    }

    private companion object {
        private const val PREEMPT_POLL_MILLIS = 12L
        private const val HEADER_TIMEOUT_MILLIS = 8_000L
    }
}

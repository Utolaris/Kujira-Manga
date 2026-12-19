package com.par9uet.jm.reader.coordinator

import com.par9uet.jm.network.imageTraffic
import android.app.ActivityManager
import android.content.Context
import androidx.core.net.toUri
import com.par9uet.jm.cache.CacheBudget
import com.par9uet.jm.image.JmImageHostHealthManager
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.reader.DecodedReaderImage
import com.par9uet.jm.reader.ReaderConcurrencyPolicy
import com.par9uet.jm.reader.ReaderDecodeProfile
import com.par9uet.jm.reader.ReaderDecodedPage
import com.par9uet.jm.reader.ReaderDynamicLimiter
import com.par9uet.jm.reader.ReaderImageHostManager
import com.par9uet.jm.reader.ReaderInFlightKey
import com.par9uet.jm.reader.ReaderInFlightRegistry
import com.par9uet.jm.reader.ReaderLoadHandle
import com.par9uet.jm.reader.ReaderNetworkScheduler
import com.par9uet.jm.reader.ReaderPage
import com.par9uet.jm.reader.ReaderPageKey
import com.par9uet.jm.reader.ReaderPagePipeline
import com.par9uet.jm.reader.ReaderPrefetchPolicy
import com.par9uet.jm.reader.ReaderRequestPriority
import com.par9uet.jm.reader.ReaderVisibleRequestTracker
import com.par9uet.jm.reader.decodeReaderDecodedFile
import com.par9uet.jm.reader.decodeReaderRawFile
import com.par9uet.jm.reader.readerAdaptivePrefetchPolicy
import com.par9uet.jm.reader.readerLogicalSourceIdentity
import com.par9uet.jm.reader.withReaderVisibleLoadDeadline
import com.par9uet.jm.reader.atom.ReaderBitmapCache
import com.par9uet.jm.reader.atom.ReaderImageDiskCache
import com.par9uet.jm.reader.atom.readerBitmapCacheBudgetBytes
import com.par9uet.jm.reader.molecule.ReaderSourceLoader
import com.par9uet.jm.storage.ReaderPreferences
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** L2 coordinator for reader request priority, decode order and resource ownership. */
class ReaderImagePipeline internal constructor(
    context: Context,
    private val readerPreferences: ReaderPreferences,
    imageHostHealthManager: JmImageHostHealthManager,
    dohManager: DohManager,
    connectionPool: okhttp3.ConnectionPool,
    private val cacheBudgetMb: StateFlow<Int>,
    private val downloadExemptFromCacheLimit: StateFlow<Boolean>,
) : ReaderPagePipeline {
    private val appContext = context.applicationContext
    private val activityManager = appContext.getSystemService(ActivityManager::class.java)
    private val concurrency = ReaderConcurrencyPolicy(
        lowRamDevice = activityManager?.isLowRamDevice ?: false,
        memoryClassMb = activityManager?.memoryClass ?: 256,
    )

    private val scopeJob = SupervisorJob()
    private val scope = CoroutineScope(scopeJob + Dispatchers.IO)
    private val networkScheduler = ReaderNetworkScheduler(
        totalConcurrency = concurrency.networkSlots,
        initialBackgroundConcurrency = concurrency.backgroundSlots(readerPreferences.prefetchCount.value),
    )
    private val decodeLimiter = ReaderDynamicLimiter(concurrency.decodeSlots)
    private val backgroundDecodeLimiter = if (concurrency.decodeSlots > 1) {
        ReaderDynamicLimiter(concurrency.decodeSlots - 1)
    } else {
        null
    }
    private val bitmapCache = ReaderBitmapCache(readerBitmapCacheBudgetBytes(concurrency.memoryClassMb))
    // 构造期就按当前总预算落上限；后续变更由 observeCacheBudget 立刻回收（不依赖下一次写入）。
    private val diskCache = ReaderImageDiskCache(
        directory = File(appContext.cacheDir, "reader_pages"),
        scope = scope,
        maxBytes = CacheBudget.readerDiskCacheBytes(
            cacheBudgetMb.value,
            downloadExemptFromCacheLimit.value,
        ),
    )
    private val visibleRequestTracker = ReaderVisibleRequestTracker()
    private val requests = ReaderInFlightRegistry<ReaderInFlightKey, ReaderDecodedPage>(
        scope = scope,
        visibleRequestTracker = visibleRequestTracker,
    )

    override val networkGeneration: StateFlow<Long> = imageHostHealthManager.networkGeneration

    // DoH is shared by the HTTP client; CDN ordering remains in the source molecule.
    // 单次请求超时严格小于可见页总预算（24s），确保卡死节点能及时触发 HOST_FAILURE 冷却并切到备用节点。
    private val httpClient = OkHttpClient.Builder()
        .dns(dohManager)
        .connectionPool(connectionPool)
        .addInterceptor(imageTraffic.cacheDuringPause)
        .addNetworkInterceptor(imageTraffic)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val imageHostManager = ReaderImageHostManager(
        httpClient = httpClient,
        scope = scope,
        healthManager = imageHostHealthManager,
    )
    private val sourceLoader = ReaderSourceLoader(
        scope = scope,
        visibleRequestTracker = visibleRequestTracker,
        diskCache = diskCache,
        networkScheduler = networkScheduler,
        imageHostManager = imageHostManager,
        httpClient = httpClient,
        remoteObserver = ReaderRemoteTelemetry(imageHostManager),
    )

    init {
        appContext.registerComponentCallbacks(bitmapCache)
        observePrefetchConcurrency()
        observeCacheBudget()
    }

    override suspend fun loadVisiblePage(page: ReaderPage): ReaderDecodedPage =
        withReaderVisibleLoadDeadline(VISIBLE_LOAD_TIMEOUT_MILLIS) {
            request(page, ReaderRequestPriority.VISIBLE, ReaderDecodeProfile.HIGH)
        }

    /** Download work is background throughput, not a visible request. */
    suspend fun loadForDownload(page: ReaderPage): ReaderDecodedPage =
        request(page, ReaderRequestPriority.BACKGROUND, ReaderDecodeProfile.DOWNLOAD)

    override suspend fun prefetchPage(page: ReaderPage) {
        if (concurrency.networkSlots == 1) {
            prefetchPageSource(page)
        } else {
            request(page, ReaderRequestPriority.PREFETCH, ReaderDecodeProfile.HIGH)
        }
    }

    /** Source-only warming keeps a single-slot device responsive and avoids bitmap heap growth. */
    override suspend fun prefetchPageSource(page: ReaderPage) {
        sourceLoader.prefetchSource(page)
    }

    override fun adaptivePrefetchPolicy(
        configuredDistance: Int,
        jumpDistance: Int,
        directionStreak: Int,
        pageVelocity: Float,
        turboMode: Boolean,
    ): ReaderPrefetchPolicy = readerAdaptivePrefetchPolicy(
        configuredDistance = configuredDistance,
        concurrency = concurrency,
        jumpDistance = jumpDistance,
        directionStreak = directionStreak,
        pageVelocity = pageVelocity,
        networkLatencyMillis = imageHostManager.preferredLatencyMillis(),
        turboMode = turboMode,
    )

    override fun warmImageConnections(page: ReaderPage) {
        imageHostManager.warmImageConnections(page.originSrc)
    }

    override fun cancelPrefetch(pageKey: ReaderPageKey): Boolean {
        val decodedCancelled = requests.cancelPrefetchMatching {
            it.page.stableIdentity() == pageKey.stableIdentity()
        } > 0
        val sourceCancelled = sourceLoader.cancelPrefetch(pageKey)
        return decodedCancelled || sourceCancelled
    }

    override fun cancelAllPrefetch() {
        requests.cancelAllPrefetch()
        sourceLoader.cancelAllPrefetch()
    }

    suspend fun clearDiskCache() = withContext(Dispatchers.IO) { diskCache.clear() }

    fun close() {
        appContext.unregisterComponentCallbacks(bitmapCache)
        requests.cancelAllPrefetch()
        sourceLoader.cancelAllPrefetch()
        diskCache.close()
        scopeJob.cancel()
        bitmapCache.clear()
        imageHostManager.close()
        httpClient.dispatcher.cancelAll()
        httpClient.connectionPool.evictAll()
    }

    private fun observePrefetchConcurrency() {
        scope.launch {
            readerPreferences.prefetchCount.collect { count ->
                networkScheduler.updateBackgroundLimit(concurrency.backgroundSlots(count))
            }
        }
    }

    /**
     * 总预算变化（「缓存控制」调档、无限制、备份恢复）后立刻把阅读磁盘缓存压回新份额。
     *
     * 组件各管各的份额：Coil 侧由 `CoverImageLoaderHolder` 重建 loader 生效，阅读侧原先只在
     * 构造期读一次值，把额度调到已用之下时 reader_pages 会一直挂在旧上限上。这里订阅同一个
     * 设置流，`updateMaxBytes` 内部按 LRU 立即回收。
     */
    private fun observeCacheBudget() {
        scope.launch {
            combine(cacheBudgetMb, downloadExemptFromCacheLimit) { totalMb, exempt ->
                CacheBudget.readerDiskCacheBytes(totalMb, exempt)
            }.collect { diskCache.updateMaxBytes(it) }
        }
    }

    private suspend fun request(
        page: ReaderPage,
        priority: ReaderRequestPriority,
        profile: ReaderDecodeProfile,
    ): ReaderDecodedPage {
        val canonicalPageKey = canonicalPageKey(page.key)
        if (profile != ReaderDecodeProfile.DOWNLOAD) {
            bitmapCache.get(canonicalPageKey, profile)?.let { cached ->
                return cached
            }
        }

        val inFlightKey = ReaderInFlightKey(canonicalPageKey, profile.cacheToken)
        return requests.request(inFlightKey, priority) { handle ->
            performLoad(page, priority, profile, canonicalPageKey, handle)
        }
    }

    private suspend fun performLoad(
        page: ReaderPage,
        priority: ReaderRequestPriority,
        profile: ReaderDecodeProfile,
        canonicalPageKey: ReaderPageKey,
        handle: ReaderLoadHandle,
    ): ReaderDecodedPage = withContext(Dispatchers.IO) {
        if (profile != ReaderDecodeProfile.DOWNLOAD) {
            bitmapCache.get(canonicalPageKey, profile)?.let { cached ->
                return@withContext cached
            }
        }

        val decodedFile = diskCache.decodedFile(page.key, profile)
        if (page.originSrc.startsWith("content://")) {
            val temporary = diskCache.createSourceTempFile()
            try {
                val uri = page.originSrc.toUri()
                requireNotNull(appContext.contentResolver.openInputStream(uri)) {
                    "无法打开本地页面输入流：$uri"
                }.use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output) }
                }
                return@withContext decodeAndCache(
                    cachePageKey = canonicalPageKey,
                    decoded = withDecodePriority(handle) { decodeReaderRawFile(temporary, page, profile) },
                    decodedFile = decodedFile,
                    profile = profile,
                )
            } finally { diskCache.discardTemporary(temporary) }
        }
        val localFile = page.localFile
        if (localFile?.isFile == true) {
            return@withContext decodeAndCache(
                cachePageKey = canonicalPageKey,
                decoded = withDecodePriority(handle) {
                    decodeReaderRawFile(localFile, page, profile)
                },
                decodedFile = decodedFile,
                profile = profile,
            )
        }

        if (profile != ReaderDecodeProfile.DOWNLOAD) {
            decodeReaderDecodedFile(decodedFile, profile)?.let { cached ->
                bitmapCache.put(canonicalPageKey, profile, cached.bitmap)
                return@withContext ReaderDecodedPage(cached.bitmap, cached.aspectRatio)
            } ?: decodedFile.takeIf(File::exists)?.delete()
        }

        var sourceLease = sourceLoader.acquire(
            page = page,
            priority = priority,
            retryFromDecode = false,
            parentHandle = handle,
        )
        var retriedAfterDecodeFailure = false
        var decodedPage: ReaderDecodedPage? = null
        try {
            while (decodedPage == null) {
                val decoded = try {
                    withDecodePriority(handle) {
                        decodeReaderRawFile(sourceLease.file, page, profile)
                    }
                } catch (error: Throwable) {
                    if (
                        !retriedAfterDecodeFailure &&
                        shouldInvalidateSourceAfterDecodeFailure(error)
                    ) {
                        retriedAfterDecodeFailure = true
                        sourceLoader.invalidate(page.key, sourceLease)
                        sourceLease.release()
                        sourceLease = sourceLoader.acquire(
                            page = page,
                            priority = priority,
                            retryFromDecode = true,
                            parentHandle = handle,
                        )
                        continue
                    }
                    throw error
                }
                sourceLoader.promote(
                    sourceLease = sourceLease,
                    forcePersistence = priority == ReaderRequestPriority.VISIBLE || handle.isVisible,
                )
                decodedPage = decodeAndCache(
                    cachePageKey = canonicalPageKey,
                    decoded = decoded,
                    decodedFile = decodedFile,
                    profile = profile,
                )
            }
        } finally {
            sourceLease.release()
        }
        checkNotNull(decodedPage)
    }

    private fun decodeAndCache(
        cachePageKey: ReaderPageKey,
        decoded: DecodedReaderImage,
        decodedFile: File,
        profile: ReaderDecodeProfile,
    ): ReaderDecodedPage {
        if (profile != ReaderDecodeProfile.DOWNLOAD) {
            bitmapCache.put(cachePageKey, profile, decoded.bitmap)
            diskCache.scheduleDecodedCacheWrite(decodedFile, decoded.bitmap, profile.webpQuality)
        }
        return ReaderDecodedPage(decoded.bitmap, decoded.aspectRatio)
    }

    private suspend fun <T> withDecodePriority(
        handle: ReaderLoadHandle,
        block: suspend () -> T,
    ): T {
        if (handle.isVisible) return decodeLimiter.withPermit(block)
        val backgroundLimiter = backgroundDecodeLimiter
        if (backgroundLimiter == null) {
            if (handle.priority == ReaderRequestPriority.PREFETCH) {
                handle.awaitVisible()
            } else {
                handle.awaitBackgroundTurn()
            }
            return decodeLimiter.withPermit(block)
        }
        if (backgroundLimiter.limit <= 0 && handle.priority == ReaderRequestPriority.PREFETCH) {
            while (!handle.isVisible && backgroundLimiter.limit <= 0) {
                delay(PRIORITY_RETRY_DELAY_MILLIS)
            }
            if (handle.isVisible) return decodeLimiter.withPermit(block)
        } else if (backgroundLimiter.limit <= 0) {
            handle.awaitBackgroundTurn()
            return decodeLimiter.withPermit(block)
        }

        while (true) {
            if (handle.isVisible) return decodeLimiter.withPermit(block)
            if (backgroundLimiter.tryAcquire()) {
                if (handle.isVisible) {
                    backgroundLimiter.release()
                    continue
                }
                return try {
                    decodeLimiter.withPermit(block)
                } finally {
                    backgroundLimiter.release()
                }
            }
            delay(PRIORITY_RETRY_DELAY_MILLIS)
        }
    }

    private fun canonicalPageKey(pageKey: ReaderPageKey): ReaderPageKey =
        pageKey.copy(sourceIdentity = readerLogicalSourceIdentity(pageKey.sourceIdentity))

    private fun shouldInvalidateSourceAfterDecodeFailure(error: Throwable): Boolean =
        error !is CancellationException && error !is OutOfMemoryError

    private companion object {
        const val PRIORITY_RETRY_DELAY_MILLIS = 24L
        const val VISIBLE_LOAD_TIMEOUT_MILLIS = 24_000L
    }
}

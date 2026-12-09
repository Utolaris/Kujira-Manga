package com.par9uet.jm.network

import android.util.Base64
import com.par9uet.jm.storage.DohPreferences
import com.par9uet.jm.storage.DohPreferencesEditor
import com.par9uet.jm.utils.applyCertificateTrust
import com.par9uet.jm.core.concurrent.backgroundIoDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * How long a replaced resolver stays alive so its in-flight lookups can finish. Roughly one DNS
 * round trip on a slow mobile link; only the retired object waits, new lookups use the new one.
 */
private const val ResolverRetireGraceMillis = 5_000L

data class DohRuntimeStatus(
    val active: Boolean = false,
    val serverName: String = "",
    val serverUrl: String = "",
    val cacheEntryCount: Int = 0,
    val lastError: String = "",
)

data class DohLatencyResult(
    val elapsedMs: Long? = null,
    val error: String = "",
)

/**
 * A process-wide DNS implementation for all app-owned OkHttp clients.
 * The DoH bootstrap client deliberately uses system DNS (or a fixed bootstrap IP)
 * so resolving the DNS server never recurses into this resolver.
 */
class DohManager internal constructor(
    private val dohPrefs: DohPreferences,
    private val dohEditor: DohPreferencesEditor,
    private val createResolver: (DohServer, Boolean, Boolean, Boolean, SecureRandom) -> DohResolver,
) : Dns {
    constructor(
        dohPrefs: DohPreferences,
        dohEditor: DohPreferencesEditor,
    ) : this(dohPrefs, dohEditor, { server, preferIpv6, useDeviceCertificates, allowFallback, random ->
        DohResolver(
            server = server,
            preferIpv6 = preferIpv6,
            useDeviceCertificates = useDeviceCertificates,
            random = random,
            allowFallback = allowFallback,
        )
    })
    private val random = SecureRandom()
    private val _status = MutableStateFlow(DohRuntimeStatus())
    val status = _status.asStateFlow()
    private val _latencyState = MutableStateFlow<Map<String, DohLatencyResult>>(emptyMap())
    val latencyState = _latencyState.asStateFlow()

    @Volatile
    private var sessionEnabled = dohPrefs.doh.value.let { it.enabled && it.autoStart }

    @Volatile
    private var resolverKey = ""

    @Volatile
    private var resolver: DohResolver? = null

    @Volatile
    private var resolverFailure: String = ""

    override fun lookup(hostname: String): List<InetAddress> {
        val setting = dohPrefs.doh.value
        val selectedResolver = ensureResolver()
        if (selectedResolver != null) {
            return try {
                selectedResolver.lookup(hostname)
            } catch (error: Exception) {
                publishStatus(lastError = error.message ?: "DoH 解析失败")
                throw error
            }
        }
        // A user-enabled DoH connection must never silently fall back to a system
        // resolver. Failing the request makes the status visible and guarantees
        // that app-owned requests are either resolved through DoH or not sent.
        if (sessionEnabled && setting.enabled) {
            throw UnknownHostException(resolverFailure.ifBlank { "DoH 解析器未就绪" })
        }
        return Dns.SYSTEM.lookup(hostname)
            .filter { address -> dohPrefs.doh.value.preferIpv6 || address is Inet4Address }
            .sortedWith(compareBy<InetAddress> { it is Inet6Address })
    }

    /** @return true only when the preference write confirmed; runtime then follows the write. */
    fun setEnabled(enabled: Boolean): Boolean {
        if (!dohEditor.persistEnabled(enabled)) return false
        sessionEnabled = enabled
        rebuildResolver()
        return true
    }

    fun setAutoStart(enabled: Boolean): Boolean = dohEditor.persistAutoStart(enabled)

    fun setAutoSelectFastest(enabled: Boolean): Boolean {
        if (!dohEditor.persistAutoSelectFastest(enabled)) return false
        rebuildResolver()
        return true
    }

    /**
     * Probes built-in routes with at most two concurrent requests and selects the fastest response.
     *
     * Deliberately not part of [init]: the probe is best-effort and must never delay the first
     * screen or the authenticated startup traffic. A switch retires the previous resolver, so the
     * caller should let that traffic settle before invoking this (see the retire grace below).
     *
     * @return the winning server, or null when auto-select is off, DoH is inactive, or nothing
     *         answered.
     */
    suspend fun autoSelectFastest(): DohServer? {
        val setting = dohPrefs.doh.value
        if (!setting.autoSelectFastest) return null
        if (!sessionEnabled || !setting.enabled) return null

        val probes = coroutineScope {
            val permits = Semaphore(4)
            builtinDohServers.map { server -> async { permits.withPermit { server to testServer(server) } } }.awaitAll()
        }
        val winner = probes
            .mapNotNull { (server, result) -> result.elapsedMs?.let { server to it } }
            .minByOrNull { (_, elapsedMs) -> elapsedMs }
            ?.first
            ?: return null
        if (winner.id != setting.serverId) selectServer(winner.id)
        return winner
    }

    fun selectServer(serverId: String): Boolean {
        if (!dohEditor.persistServer(serverId)) return false
        rebuildResolver()
        return true
    }

    fun saveCustomServer(name: String, url: String): Boolean {
        require(isValidDohUrl(url)) { "请输入 HTTPS DoH 地址" }
        if (!dohEditor.persistCustomServer(name, url)) return false
        rebuildResolver()
        return true
    }

    fun setUseDeviceCertificates(enabled: Boolean): Boolean {
        if (!dohEditor.persistUseDeviceCertificates(enabled)) return false
        rebuildResolver()
        return true
    }

    fun setPreferIpv6(enabled: Boolean): Boolean {
        if (!dohEditor.persistPreferIpv6(enabled)) return false
        rebuildResolver()
        return true
    }

    fun clearCache() {
        resolver?.clearCache()
        publishStatus(lastError = "")
    }

    fun onNetworkChanged() {
        resolver?.onNetworkChanged()
        publishStatus(lastError = "")
    }

    suspend fun testServer(server: DohServer): DohLatencyResult = withContext(backgroundIoDispatcher()) {
        val startedAt = System.nanoTime()
        var testResolver: DohResolver? = null
        val result = runCatching {
            val setting = dohPrefs.doh.value
            val resolver = DohResolver(
                server = server,
                preferIpv6 = setting.preferIpv6,
                useDeviceCertificates = setting.useDeviceCertificates,
                random = random,
                connectTimeoutSeconds = 2,
                readTimeoutSeconds = 3,
                callTimeoutSeconds = 3,
                allowFallback = false,
            )
            testResolver = resolver
            resolver.lookup("www.qq.com")
            DohLatencyResult(elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt))
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            DohLatencyResult(error = error.message ?: "测试失败")
        }.also {
            testResolver?.close()
        }
        _latencyState.value = _latencyState.value + (server.id to result)
        result
    }

    /** Activates DoH at app start according to the persisted enable/auto-start choices. */
    suspend fun init() {
        val setting = dohPrefs.doh.value
        sessionEnabled = setting.enabled && setting.autoStart
        ensureResolver()
    }

    // Rebuild publishes the key before constructing the TLS client. Readers must take the
    // same lock or they can accept the new key while still seeing the old (possibly null) resolver.
    @Synchronized
    private fun ensureResolver(): DohResolver? {
        val setting = dohPrefs.doh.value
        val key = setting.resolverKey(sessionEnabled)
        if (key != resolverKey) rebuildResolver()
        return resolver
    }

    @Synchronized
    private fun rebuildResolver() {
        val setting = dohPrefs.doh.value
        val key = setting.resolverKey(sessionEnabled)
        resolverKey = key
        resolverFailure = ""
        val previousResolver = resolver
        resolver = if (sessionEnabled && setting.enabled) {
            runCatching {
                createResolver(
                    setting.toDohServer(),
                    setting.preferIpv6,
                    setting.useDeviceCertificates,
                    setting.autoSelectFastest,
                    random,
                )
            }.onFailure { error ->
                resolverFailure = error.message ?: "DoH 解析器初始化失败"
            }.getOrNull()
        } else {
            null
        }
        // Switching resolvers cancels outstanding lookups on the previous resolver (close →
        // cancelAll), which surfaces to the caller as a failed request. Retiring it on a delay
        // instead lets lookups already in flight finish - this is what makes a startup auto-switch
        // safe while the first requests are still resolving.
        if (previousResolver != null && previousResolver !== resolver) {
            Thread {
                runCatching { Thread.sleep(ResolverRetireGraceMillis) }
                runCatching { previousResolver.close() }
            }.apply { isDaemon = true }.start()
        }
        publishStatus(lastError = resolverFailure)
    }

    private fun publishStatus(lastError: String = _status.value.lastError) {
        val activeResolver = resolver
        _status.value = DohRuntimeStatus(
            active = activeResolver != null,
            serverName = activeResolver?.server?.name.orEmpty(),
            serverUrl = activeResolver?.server?.displayUrl.orEmpty(),
            cacheEntryCount = activeResolver?.cacheSize ?: 0,
            lastError = lastError,
        )
    }
}

internal class DohResolver(
    val server: DohServer,
    private val preferIpv6: Boolean,
    useDeviceCertificates: Boolean,
    @Suppress("UNUSED_PARAMETER") random: SecureRandom,
    connectTimeoutSeconds: Long = 4,
    readTimeoutSeconds: Long = 5,
    callTimeoutSeconds: Long = 8,
    allowFallback: Boolean = true,
    buildClient: (OkHttpClient.Builder) -> OkHttpClient = {
        it.applyCertificateTrust(includeDeviceCertificates = useDeviceCertificates).build()
    },
) : Dns {
    private data class CachedAddress(
        val addresses: List<InetAddress>,
        val expiresAt: Long,
    )

    private val cache = ConcurrentHashMap<String, CachedAddress>()
    private val cacheLock = Any()
    private val singleFlight = SingleFlightDohLookup<String, List<InetAddress>>()
    private val networkGeneration = AtomicLong(0L)
    val cacheSize: Int get() = cache.size

    private val candidateEndpoints: List<String> = if (allowFallback) {
        buildDohCandidateEndpoints(server)
    } else {
        listOf(server.endpointUrl)
    }

    private val bootstrapDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (server.bootstrapHost != null && hostname.equals(server.bootstrapHost, ignoreCase = true)) {
                return server.bootstrapIps.map { InetAddress.getByName(it) }
            }
            val builtinMatch = builtinDohServers.firstOrNull {
                it.bootstrapHost != null && hostname.equals(it.bootstrapHost, ignoreCase = true)
            }
            if (builtinMatch != null) {
                return builtinMatch.bootstrapIps.map { InetAddress.getByName(it) }
            }
            return Dns.SYSTEM.lookup(hostname).let { addresses ->
                if (preferIpv6) addresses else addresses.filterIsInstance<Inet4Address>()
            }
        }
    }
    private val client = buildClient(
        OkHttpClient.Builder()
            .dns(bootstrapDns)
            .connectionPool(ConnectionPool(4, 60, TimeUnit.SECONDS))
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true),
    )

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isIpLiteral()) {
            val address = InetAddress.getByName(hostname)
            if (!preferIpv6 && address !is Inet4Address) {
                throw UnknownHostException("IPv6 已关闭：$hostname")
            }
            return listOf(address)
        }
        val key = hostname.lowercase()
        val now = System.currentTimeMillis()
        val lookupGeneration = synchronized(cacheLock) {
            cache[key]?.takeIf { it.expiresAt > now }?.let { return it.addresses }
            networkGeneration.get()
        }
        val flightKey = "$lookupGeneration:$key"

        return singleFlight.execute(flightKey) {
            val freshNow = System.currentTimeMillis()
            synchronized(cacheLock) {
                if (networkGeneration.get() == lookupGeneration) {
                    cache[key]?.takeIf { it.expiresAt > freshNow }?.let { return@execute it.addresses }
                }
            }
            try {
                val records = resolveFreshRecords(hostname)
                val ttlSeconds = records.minOf { it.ttlSeconds }.coerceIn(20L, 24 * 60 * 60L)
                val addresses = records.map { it.address }
                synchronized(cacheLock) {
                    if (networkGeneration.get() == lookupGeneration) {
                        if (cache.size >= MAX_DOH_CACHE_ENTRIES) { evictExpiredOrOldest(freshNow) }
                        cache[key] = CachedAddress(addresses, freshNow + ttlSeconds * 1000L)
                    }
                }
                addresses
            } catch (negative: DohAuthoritativeNegativeException) {
                // NXDOMAIN 是明确否定应答，不得复用过期旧地址。
                synchronized(cacheLock) { cache.remove(key) }
                throw negative
            } catch (error: Exception) {
                val stale = synchronized(cacheLock) {
                    if (networkGeneration.get() == lookupGeneration) cache[key] else null
                }
                if (stale != null && freshNow - stale.expiresAt in 0..DOH_STALE_GRACE_MILLIS) {
                    stale.addresses
                } else {
                    throw error
                }
            }
        }
    }

    private fun resolveFreshRecords(hostname: String): List<DohDnsRecord> {
        val records = if (preferIpv6) {
            val (aResult, aaaaResult) = resolveDualStackResults(
                mergeWindowMillis = DOH_DUAL_STACK_MERGE_WINDOW_MILLIS,
                fetchA = { runCatching { resolve(hostname, DohPacketParser.TYPE_A) } },
                fetchAaaa = { runCatching { resolve(hostname, DohPacketParser.TYPE_AAAA) } },
                executor = client.dispatcher.executorService,
            )
            mergeDualStackRecords(hostname, aResult, aaaaResult)
        } else {
            resolve(hostname, DohPacketParser.TYPE_A).distinctBy { it.address.hostAddress }
        }
        if (records.isEmpty()) {
            throw UnknownHostException("DoH 未返回 $hostname 的地址")
        }
        return records
    }

    private fun evictExpiredOrOldest(now: Long) {
        cache.entries.removeIf { it.value.expiresAt <= now }
        if (cache.size >= MAX_DOH_CACHE_ENTRIES) {
            cache.entries.minByOrNull { it.value.expiresAt }?.key?.let { cache.remove(it) }
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            networkGeneration.incrementAndGet()
            cache.clear()
        }
    }

    fun onNetworkChanged() {
        synchronized(cacheLock) {
            networkGeneration.incrementAndGet()
            cache.clear()
        }
        client.connectionPool.evictAll()
    }

    fun close() {
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun resolve(hostname: String, type: Int): List<DohDnsRecord> {
        val query = createQuery(hostname, type)
        val encoded = Base64.encodeToString(query, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return executeDohWithRetryAndFallback(candidateEndpoints) { endpointUrl ->
            val endpoint = endpointUrl.toHttpUrlOrNull()
                ?: throw UnknownHostException("DoH 地址无效")
            val request = Request.Builder()
                .url(endpoint.newBuilder().addQueryParameter("dns", encoded).build())
                .header("Accept", "application/dns-message")
                .header("User-Agent", "Kujira-Manga-DoH")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw UnknownHostException("DoH 服务返回 HTTP ${response.code}")
                }
                val bytes = response.body.bytes()
                DohPacketParser.parse(bytes, type)
            }
        }
    }

    private fun createQuery(hostname: String, type: Int): ByteArray {
        val labels = hostname.trimEnd('.').split('.')
        if (labels.isEmpty() || labels.any { it.isBlank() || it.length > 63 }) {
            throw UnknownHostException("域名格式无效：$hostname")
        }
        return ByteArrayOutputStream().apply {
            // RFC 8484 §4.1 recommends ID = 0 for DoH GET queries to maximize HTTP caching.
            writeU16(0)
            writeU16(0x0100) // Recursion desired.
            writeU16(1)
            writeU16(0)
            writeU16(0)
            writeU16(0)
            labels.forEach { label ->
                val bytes = label.toByteArray(Charsets.US_ASCII)
                write(bytes.size)
                write(bytes)
            }
            write(0)
            writeU16(type)
            writeU16(DohPacketParser.CLASS_IN)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write((value shr 8) and 0xff)
        write(value and 0xff)
    }

}

private fun com.par9uet.jm.storage.DohSettingsState.toDohServer(): DohServer = resolveDohServer(
    selectedId = serverId,
    customName = customServerName,
    customUrl = customServerUrl,
)

internal fun mergeDualStackRecords(
    hostname: String,
    aResult: Result<List<DohDnsRecord>>,
    aaaaResult: Result<List<DohDnsRecord>>,
): List<DohDnsRecord> {
    val merged = (aaaaResult.getOrDefault(emptyList()) + aResult.getOrDefault(emptyList()))
        .distinctBy { it.address.hostAddress }
    if (merged.isEmpty()) {
        val aError = aResult.exceptionOrNull()
        val aaaaError = aaaaResult.exceptionOrNull()
        // 两族均无可用地址时优先保留明确的 NXDOMAIN 否定应答，防止外层退化为复用过期旧地址。
        val authoritativeNegative = (aError as? DohAuthoritativeNegativeException)
            ?: (aaaaError as? DohAuthoritativeNegativeException)
        if (authoritativeNegative != null) throw authoritativeNegative
        val cause = aError ?: aaaaError
        if (cause is UnknownHostException) throw cause
        throw UnknownHostException(cause?.message ?: "DoH 未返回 $hostname 的地址")
    }
    return merged
}

internal fun com.par9uet.jm.storage.DohSettingsState.resolverKey(sessionEnabled: Boolean): String = listOf(
    enabled,
    sessionEnabled,
    autoSelectFastest,
    serverId,
    customServerName,
    customServerUrl,
    useDeviceCertificates,
    preferIpv6,
).joinToString("|")

/**
 * Built-in DoH servers get one alternate built-in endpoint as fallback (never system DNS);
 * custom DoH servers stay strictly on the user-configured endpoint.
 */
internal fun buildDohCandidateEndpoints(server: DohServer): List<String> {
    if (server.id == DOH_SERVER_CUSTOM) return listOf(server.endpointUrl)
    return buildList {
        add(server.endpointUrl)
        builtinDohServers
            .map { it.endpointUrl }
            .firstOrNull { !it.equals(server.endpointUrl, ignoreCase = true) }
            ?.let(::add)
    }
}

/**
 * Retries the primary DoH endpoint once on fast transient I/O failure when budget remains, then
 * tries any fallback built-in DoH endpoints within [totalBudgetMillis] before throwing [UnknownHostException].
 */
internal fun <T> executeDohWithRetryAndFallback(
    endpoints: List<String>,
    totalBudgetMillis: Long = DOH_TOTAL_BUDGET_MILLIS,
    clockMillis: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    execute: (String) -> T,
): T {
    require(endpoints.isNotEmpty()) { "DoH endpoints must not be empty" }
    val budgetMs = totalBudgetMillis.coerceAtLeast(1L)
    val deadlineMs = clockMillis() + budgetMs
    var lastError: Throwable? = null
    for ((index, endpoint) in endpoints.withIndex()) {
        val maxAttempts = if (index == 0) 2 else 1
        for (attempt in 0 until maxAttempts) {
            val remainingMs = deadlineMs - clockMillis()
            if (remainingMs <= 0L) {
                break
            }
            // 主端点第一次就耗时过半且存在备用节点时，直接切到备用节点，避免在慢主端点上二次阻塞。
            if (index == 0 && attempt > 0 && endpoints.size > 1 && remainingMs < budgetMs / 2) {
                break
            }
            try {
                return execute(endpoint)
            } catch (negative: DohAuthoritativeNegativeException) {
                // 域名不存在属于明确否定应答，不再重试也不切换其他 DoH 服务商。
                throw negative
            } catch (error: IOException) {
                lastError = error
            }
        }
        if (clockMillis() >= deadlineMs) break
    }
    val cause = lastError
    if (cause is UnknownHostException) throw cause
    throw UnknownHostException(cause?.message ?: "DoH 解析失败")
}

internal fun <T> resolveDualStackResults(
    mergeWindowMillis: Long = DOH_DUAL_STACK_MERGE_WINDOW_MILLIS,
    fetchA: () -> Result<List<T>>,
    fetchAaaa: () -> Result<List<T>>,
    executor: Executor,
): Pair<Result<List<T>>, Result<List<T>>> {
    val aFuture = CompletableFuture.supplyAsync({ fetchA() }, executor)
    val aaaaFuture = CompletableFuture.supplyAsync({ fetchAaaa() }, executor)
    CompletableFuture.anyOf(aFuture, aaaaFuture).get()

    fun awaitOther(
        firstResult: Result<List<T>>,
        otherFuture: CompletableFuture<Result<List<T>>>,
    ): Result<List<T>> {
        val hasUsableRecords = firstResult.getOrNull()?.isNotEmpty() == true
        return if (hasUsableRecords && mergeWindowMillis > 0L) {
            try {
                otherFuture.get(mergeWindowMillis, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                Result.failure(SocketTimeoutException("DoH dual-stack merge window elapsed"))
            }
        } else if (hasUsableRecords) {
            otherFuture.getNow(Result.failure(SocketTimeoutException("DoH dual-stack merge window elapsed")))
        } else {
            otherFuture.get()
        }
    }

    return if (aFuture.isDone) {
        val a = aFuture.get()
        val aaaa = awaitOther(a, aaaaFuture)
        a to aaaa
    } else {
        val aaaa = aaaaFuture.get()
        val a = awaitOther(aaaa, aFuture)
        a to aaaa
    }
}

private const val MAX_DOH_CACHE_ENTRIES = 256
private const val DOH_STALE_GRACE_MILLIS = 10L * 60L * 1_000L
private const val DOH_TOTAL_BUDGET_MILLIS = 6_000L
private const val DOH_DUAL_STACK_MERGE_WINDOW_MILLIS = 200L

/**
 * Coalesces concurrent lookups for the same hostname into one in-flight DoH request so bursts
 * (e.g., dense cover grids) do not trigger redundant DoH queries or rate limiting.
 */
internal class SingleFlightDohLookup<K : Any, V> {
    private val inFlight = ConcurrentHashMap<K, CompletableFuture<V>>()

    fun execute(key: K, block: () -> V): V {
        val created = CompletableFuture<V>()
        val existing = inFlight.putIfAbsent(key, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (error: java.util.concurrent.ExecutionException) {
                throw error.cause ?: error
            }
        }
        return try {
            val value = block()
            created.complete(value)
            value
        } catch (error: Throwable) {
            created.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(key, created)
        }
    }
}

private fun String.isIpLiteral(): Boolean =
    matches(Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")) || contains(':')

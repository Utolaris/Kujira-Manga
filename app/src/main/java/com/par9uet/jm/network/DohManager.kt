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
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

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
    private val createResolver: (DohServer, Boolean, Boolean, SecureRandom) -> DohResolver,
) : Dns {
    constructor(
        dohPrefs: DohPreferences,
        dohEditor: DohPreferencesEditor,
    ) : this(dohPrefs, dohEditor, ::DohResolver)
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

    fun setAutoSelectFastest(enabled: Boolean): Boolean =
        dohEditor.persistAutoSelectFastest(enabled)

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
            val permits = Semaphore(2)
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
        // 首屏请求（内置分类、/promote 等）走不带 DoH 的内置客户端，因此这里通常是首次创建解析器；
        // 若阅读器等路径已经先建好，ensureResolver 只在 key 变化时重建，不会关闭现有解析器、
        // 打断正在恢复阅读的请求。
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
    private val random: SecureRandom,
) : Dns {
    private data class CachedAddress(
        val addresses: List<InetAddress>,
        val expiresAt: Long,
    )

    private val cache = ConcurrentHashMap<String, CachedAddress>()
    val cacheSize: Int get() = cache.size

    private val bootstrapDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            if (server.bootstrapHost != null && hostname.equals(server.bootstrapHost, ignoreCase = true)) {
                server.bootstrapIps.map { InetAddress.getByName(it) }
            } else {
                Dns.SYSTEM.lookup(hostname).let { addresses ->
                    if (preferIpv6) addresses else addresses.filterIsInstance<Inet4Address>()
                }
            }
        }
    private val client = OkHttpClient.Builder()
        .dns(bootstrapDns)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .applyCertificateTrust(includeDeviceCertificates = useDeviceCertificates)
        .build()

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
        cache[key]?.takeIf { it.expiresAt > now }?.let { return it.addresses }

        // IPv6 is opt-in. When disabled, do not even query AAAA records so a device
        // without IPv6 routing cannot fail before trying the usable IPv4 address.
        val types = if (preferIpv6) {
            listOf(DohPacketParser.TYPE_AAAA, DohPacketParser.TYPE_A)
        } else {
            listOf(DohPacketParser.TYPE_A)
        }
        val records = types.flatMap { type -> resolve(hostname, type) }
            .distinctBy { it.address.hostAddress }
        if (records.isEmpty()) {
            throw UnknownHostException("DoH 未返回 $hostname 的地址")
        }
        val ttlSeconds = records.minOf { it.ttlSeconds }.coerceIn(20L, 24 * 60 * 60L)
        val addresses = records.map { it.address }
        cache[key] = CachedAddress(addresses, now + ttlSeconds * 1000L)
        return addresses
    }

    fun clearCache() = cache.clear()

    fun close() {
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun resolve(hostname: String, type: Int): List<DohDnsRecord> {
        val query = createQuery(hostname, type)
        val encoded = Base64.encodeToString(query, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val endpoint = server.endpointUrl.toHttpUrlOrNull()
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
            return DohPacketParser.parse(bytes, type)
        }
    }

    private fun createQuery(hostname: String, type: Int): ByteArray {
        val labels = hostname.trimEnd('.').split('.')
        if (labels.isEmpty() || labels.any { it.isBlank() || it.length > 63 }) {
            throw UnknownHostException("域名格式无效：$hostname")
        }
        return ByteArrayOutputStream().apply {
            val id = random.nextInt(0x10000)
            writeU16(id)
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

internal fun com.par9uet.jm.storage.DohSettingsState.resolverKey(sessionEnabled: Boolean): String = listOf(
    enabled,
    sessionEnabled,
    serverId,
    customServerName,
    customServerUrl,
    useDeviceCertificates,
    preferIpv6,
).joinToString("|")

private fun String.isIpLiteral(): Boolean =
    matches(Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")) || contains(':')

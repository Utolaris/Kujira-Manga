package com.par9uet.jm.network

import com.par9uet.jm.storage.DohPreferences
import com.par9uet.jm.storage.DohPreferencesEditor
import com.par9uet.jm.storage.DohSettingsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DohManagerTest {
    @Test
    fun `disabled DoH uses system resolver and publishes inactive status`() {
        val prefs = FakePreferences(DohSettingsState(enabled = false, autoStart = false))
        val manager = DohManager(prefs, FakeEditor(prefs))

        val addresses = manager.lookup("127.0.0.1")

        assertEquals(listOf("127.0.0.1"), addresses.map { it.hostAddress })
        assertFalse(manager.status.value.active)
    }

    @Test
    fun `auto start remains off until explicitly enabled`() = runTest {
        val prefs = FakePreferences(DohSettingsState(enabled = true, autoStart = false))
        val editor = FakeEditor(prefs)
        val manager = DohManager(prefs, editor) { _, _, _, _, _ ->
            throw IllegalStateException("TLS client unavailable in unit test")
        }

        manager.init()
        assertFalse(manager.status.value.active)

        manager.setEnabled(true)
        assertEquals(true, editor.enabled)
        assertFalse(manager.status.value.active)

        // An enabled DoH session must never fall through to Dns.SYSTEM when the resolver is unavailable.
        assertThrows(UnknownHostException::class.java) { manager.lookup("example.com") }
    }

    @Test
    fun `server selection and custom server validation update persisted settings`() {
        val prefs = FakePreferences(DohSettingsState(enabled = false))
        val editor = FakeEditor(prefs)
        val manager = DohManager(prefs, editor)

        manager.selectServer(DOH_SERVER_ALIDNS)
        assertEquals(DOH_SERVER_ALIDNS, editor.serverId)

        manager.saveCustomServer("测试", "https://dns.example/dns-query")
        assertEquals(DOH_SERVER_CUSTOM, editor.serverId)
        assertEquals("测试", editor.customName)
        assertEquals("https://dns.example/dns-query", editor.customUrl)
    }

    @Test
    fun `auto select fastest preference round-trips through the editor`() {
        val prefs = FakePreferences(DohSettingsState())
        val manager = DohManager(prefs, FakeEditor(prefs))

        assertEquals(true, manager.setAutoSelectFastest(false))
        assertFalse(prefs.doh.value.autoSelectFastest)
    }

    @Test
    fun `auto select is skipped without probing when disabled or DoH is inactive`() = runTest {
        // Both guards must return before any probe is attempted, otherwise a disabled feature would
        // still pay for four DNS lookups on every launch.
        val autoSelectOff = FakePreferences(
            DohSettingsState(enabled = true, autoStart = true, autoSelectFastest = false)
        )
        assertEquals(null, DohManager(autoSelectOff, FakeEditor(autoSelectOff)).autoSelectFastest())

        val dohOff = FakePreferences(
            DohSettingsState(enabled = false, autoStart = true, autoSelectFastest = true)
        )
        assertEquals(null, DohManager(dohOff, FakeEditor(dohOff)).autoSelectFastest())
    }

    private class FakePreferences(initial: DohSettingsState) : DohPreferences {
        override val doh = MutableStateFlow(initial)
    }

    private class FakeEditor(private val prefs: FakePreferences) : DohPreferencesEditor {
        var enabled = prefs.doh.value.enabled
        var serverId = prefs.doh.value.serverId
        var customName = prefs.doh.value.customServerName
        var customUrl = prefs.doh.value.customServerUrl

        override fun persistEnabled(enabled: Boolean): Boolean {
            this.enabled = enabled
            prefs.doh.value = prefs.doh.value.copy(enabled = enabled)
            return true
        }

        override fun persistAutoStart(enabled: Boolean): Boolean {
            prefs.doh.value = prefs.doh.value.copy(autoStart = enabled)
            return true
        }

        override fun persistAutoSelectFastest(enabled: Boolean): Boolean {
            prefs.doh.value = prefs.doh.value.copy(autoSelectFastest = enabled)
            return true
        }

        override fun persistServer(serverId: String): Boolean {
            this.serverId = serverId
            prefs.doh.value = prefs.doh.value.copy(serverId = serverId)
            return true
        }

        override fun persistCustomServer(name: String, url: String): Boolean {
            serverId = DOH_SERVER_CUSTOM
            customName = name
            customUrl = url
            prefs.doh.value = prefs.doh.value.copy(
                serverId = DOH_SERVER_CUSTOM,
                customServerName = name,
                customServerUrl = url,
            )
            return true
        }

        override fun persistUseDeviceCertificates(enabled: Boolean): Boolean {
            prefs.doh.value = prefs.doh.value.copy(useDeviceCertificates = enabled)
            return true
        }

        override fun persistPreferIpv6(enabled: Boolean): Boolean {
            prefs.doh.value = prefs.doh.value.copy(preferIpv6 = enabled)
            return true
        }
    }

    @Test
    fun `built-in DoH server retries primary once then falls back to alternate built-in endpoint`() {
        val endpoints = buildDohCandidateEndpoints(builtinDohServers.first())
        assertEquals(2, endpoints.size)
        val attempted = mutableListOf<String>()
        val result = executeDohWithRetryAndFallback(endpoints) { endpoint ->
            attempted += endpoint
            if (attempted.size < 3) throw java.net.SocketTimeoutException("transient timeout")
            "ok-from-fallback"
        }
        assertEquals("ok-from-fallback", result)
        assertEquals(listOf(endpoints[0], endpoints[0], endpoints[1]), attempted)
    }

    @Test
    fun `custom DoH server stays strictly on its configured endpoint without built-in fallback`() {
        val custom = DohServer(id = DOH_SERVER_CUSTOM, name = "Custom", displayUrl = "https://dns.example/dns-query")
        assertEquals(listOf("https://dns.example/dns-query"), buildDohCandidateEndpoints(custom))
    }

    @Test
    fun `single flight coalesces concurrent DoH lookups for the same host`() {
        val singleFlight = SingleFlightDohLookup<String, String>()
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = List(4) {
                pool.submit<String> {
                    singleFlight.execute("cdn.example") {
                        calls.incrementAndGet()
                        started.countDown()
                        release.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        "1.2.3.4"
                    }
                }
            }
            assertEquals(true, started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(40)
            release.countDown()
            assertEquals(List(4) { "1.2.3.4" }, futures.map { it.get(2, java.util.concurrent.TimeUnit.SECONDS) })
            assertEquals(1, calls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `builtin DoH servers only keep the four Alibaba and Tencent providers`() {
        val expectedIds = listOf(
            DOH_SERVER_TENCENT,
            DOH_SERVER_ALIDNS,
            DOH_SERVER_ALIDNS_223_5,
            DOH_SERVER_ALIDNS_223_6,
        )
        assertEquals(expectedIds, builtinDohServers.map { it.id })
        builtinDohServers.forEach { server ->
            assertEquals(true, server.bootstrapIps.isNotEmpty())
            assertEquals(true, isValidDohUrl(server.endpointUrl))
        }
        // Removed legacy provider IDs fall back to the first built-in server.
        assertEquals(DOH_SERVER_TENCENT, resolveDohServer("cloudflare", "", "").id)
        assertEquals(DOH_SERVER_TENCENT, resolveDohServer("google", "", "").id)
        assertEquals(DOH_SERVER_TENCENT, resolveDohServer("quad9", "", "").id)
    }

    @Test
    fun `NXDOMAIN is treated as authoritative negative without retry or provider failover`() {
        // Minimal 12-byte DNS response header with RCODE=3 (NXDOMAIN).
        val nxdomainPacket = byteArrayOf(
            0x00, 0x00, // ID
            0x81.toByte(), 0x83.toByte(), // QR=1, RD=1, RA=1, RCODE=3 (NXDOMAIN)
            0x00, 0x00, // QDCOUNT=0
            0x00, 0x00, // ANCOUNT=0
            0x00, 0x00, // NSCOUNT=0
            0x00, 0x00, // ARCOUNT=0
        )
        assertThrows(DohAuthoritativeNegativeException::class.java) {
            DohPacketParser.parse(nxdomainPacket, DohPacketParser.TYPE_A)
        }

        val endpoints = buildDohCandidateEndpoints(builtinDohServers.first())
        val attempted = mutableListOf<String>()
        assertThrows(DohAuthoritativeNegativeException::class.java) {
            executeDohWithRetryAndFallback(endpoints) { endpoint ->
                attempted += endpoint
                throw DohAuthoritativeNegativeException(DohPacketParser.RCODE_NXDOMAIN, "NXDOMAIN")
            }
        }
        assertEquals(listOf(endpoints.first()), attempted)
    }

    @Test
    fun `mergeDualStackRecords preserves NXDOMAIN when A times out and AAAA returns NXDOMAIN`() {
        val aTimeout = Result.failure<List<DohDnsRecord>>(java.net.SocketTimeoutException("A timeout"))
        val aaaaNxdomain = Result.failure<List<DohDnsRecord>>(
            DohAuthoritativeNegativeException(DohPacketParser.RCODE_NXDOMAIN, "NXDOMAIN"),
        )
        assertThrows(DohAuthoritativeNegativeException::class.java) {
            mergeDualStackRecords("missing.example", aTimeout, aaaaNxdomain)
        }
    }

    @Test
    fun `fixed DoH mode disables cross-provider fallback when autoSelectFastest is false`() {
        val prefs = FakePreferences(
            DohSettingsState(enabled = true, autoStart = true, autoSelectFastest = false, serverId = DOH_SERVER_TENCENT),
        )
        val editor = FakeEditor(prefs)
        var capturedAllowFallback: Boolean? = null
        val manager = DohManager(prefs, editor) { server, preferIpv6, useDeviceCerts, allowFallback, random ->
            capturedAllowFallback = allowFallback
            DohResolver(
                server = server,
                preferIpv6 = preferIpv6,
                useDeviceCertificates = useDeviceCerts,
                random = random,
                allowFallback = allowFallback,
                buildClient = { it.build() },
            )
        }
        assertEquals(true, manager.setEnabled(true))
        assertEquals(false, capturedAllowFallback)

        assertEquals(true, manager.setAutoSelectFastest(true))
        assertEquals(true, capturedAllowFallback)
    }

    @Test
    fun `executeDohWithRetryAndFallback jumps straight to fallback when slow primary exceeds half budget`() {
        var nowMs = 0L
        val endpoints = listOf("https://primary.example/dns-query", "https://fallback.example/dns-query")
        val attempted = mutableListOf<String>()
        val result = executeDohWithRetryAndFallback(
            endpoints = endpoints,
            totalBudgetMillis = 6_000L,
            clockMillis = { nowMs },
        ) { endpoint ->
            attempted += endpoint
            if (endpoint == endpoints[0]) {
                nowMs += 3_500L
                throw java.net.SocketTimeoutException("slow primary")
            }
            "ok-fast-fallback"
        }

        assertEquals("ok-fast-fallback", result)
        assertEquals(endpoints, attempted)
    }

    @Test
    fun `resolveDualStackResults returns fast A result without waiting on slow AAAA query`() {
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val startedAt = System.nanoTime()
            val v4 = DohDnsRecord(java.net.InetAddress.getByName("1.2.3.4"), 60L)
            val (aResult, aaaaResult) = resolveDualStackResults(
                mergeWindowMillis = 80L,
                fetchA = { Result.success(listOf(v4)) },
                fetchAaaa = {
                    Thread.sleep(2_000L)
                    Result.success(emptyList())
                },
                executor = executor,
            )
            val elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

            assertEquals(listOf(v4), aResult.getOrThrow())
            assertTrue(aaaaResult.isFailure)
            assertTrue("dual-stack took too long: ${elapsedMs}ms", elapsedMs < 800L)
        } finally {
            executor.shutdownNow()
        }
    }
}

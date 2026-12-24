package com.par9uet.jm.network

import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test

class AppHttpClientDoHDeviceTest {
    @Test
    fun sharedCookielessClientUsesTheInjectedDns() {
        val host = "cdn-probe.invalid"
        val dnsCalled = AtomicBoolean(false)
        val hosts = CopyOnWriteArrayList<String>()
        val dns = Dns { hostname ->
            hosts += hostname
            dnsCalled.set(true)
            // Terminate at the resolver: no external CDN or network availability is needed.
            throw UnknownHostException("controlled DNS failure")
        }
        val http = createSharedCookielessDohClient(dns, ConnectionPool())
        try {
            val request = Request.Builder().url("https://$host/").head().build()
            val failed = runCatching { http.newCall(request).execute().use { } }.exceptionOrNull()
            assertTrue("Expected controlled DNS failure, got $failed", failed is UnknownHostException)
            assertTrue("The shared client bypassed the injected DNS", dnsCalled.get())
            assertTrue(hosts.isNotEmpty() && hosts.all { it == host })
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}

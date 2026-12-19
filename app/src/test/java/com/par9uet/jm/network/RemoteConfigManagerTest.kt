package com.par9uet.jm.network

import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.core.network.NetWorkResult
import java.lang.reflect.Type
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteConfigManagerTest {
    @Test fun successfulImageHostSurvivesRestartAndExpiresAfterSixHours() = runTest {
        var now = 100L
        var calls = 0
        val store = object : RemoteConfigStore {
            val values = mutableMapOf<String, Any?>()
            @Suppress("UNCHECKED_CAST")
            override fun <T> get(key: String, type: Type): T? = values[key] as T?
            override fun <T> set(key: String, value: T) { values[key] = value }
        }
        val fetch = RemoteSettingFetch { NetWorkResult.Success(RemoteSetting("cdn${++calls}.test")) }
        RemoteConfigManager(fetch, store) { now }.refresh()
        val restarted = RemoteConfigManager(fetch, store) { now }
        now += 6 * 60 * 60 * 1000 - 1
        restarted.refresh()
        assertEquals(1, calls)
        assertEquals("cdn1.test", restarted.remoteImageHost.value)
        now++
        restarted.refresh()
        assertEquals("cdn2.test", restarted.remoteImageHost.value)
    }
}

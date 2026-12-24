package com.par9uet.jm.network

import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.core.network.NetWorkResult
import java.lang.reflect.Type
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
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
            override fun <T> set(key: String, value: T): Boolean { values[key] = value; return true }
        }
        val fetch = RemoteSettingFetch { NetWorkResult.Success(RemoteSetting("cdn${++calls}.test")) }
        RemoteConfigManager(fetch, store, MutableStateFlow("a"), backgroundScope) { now }.refresh()
        val restarted = RemoteConfigManager(fetch, store, MutableStateFlow("a"), backgroundScope) { now }
        now += 6 * 60 * 60 * 1000 - 1
        restarted.refresh()
        assertEquals(1, calls)
        assertEquals("cdn1.test", restarted.remoteImageHost.value)
        now++
        restarted.refresh()
        assertEquals("cdn2.test", restarted.remoteImageHost.value)
    }

    @Test fun onlySuccessfulSelectionsSurviveRestartAndRefresh() = runTest {
        var now = 10L
        val requests = mutableListOf<Int>()
        val store = object : RemoteConfigStore {
            var saved: Any? = null
            var writable = true
            @Suppress("UNCHECKED_CAST")
            override fun <T> get(key: String, type: Type): T? = saved as T?
            override fun <T> set(key: String, value: T): Boolean {
                if (writable) saved = value
                return writable
            }
        }
        val fetch = RemoteSettingFetch { id ->
            requests += id
            when (id) {
                2 -> NetWorkResult.Error("offline")
                3 -> NetWorkResult.Success(RemoteSetting(""))
                else -> NetWorkResult.Success(RemoteSetting("cdn$id.test"))
            }
        }
        val manager = RemoteConfigManager(fetch, store, MutableStateFlow("a"), backgroundScope) { now }
        manager.refresh()
        assertEquals(NetWorkResult.Success(Unit), manager.select(4))
        assertEquals("cdn4.test", manager.remoteImageHost.value)
        manager.select(2)
        manager.select(3)
        store.writable = false
        manager.select(1)
        assertEquals(4, manager.config.value.sourceId)
        assertEquals("cdn4.test", manager.remoteImageHost.value)
        store.writable = true
        val restarted = RemoteConfigManager(fetch, store, MutableStateFlow("a"), backgroundScope) { now }
        assertEquals(4, restarted.config.value.sourceId)
        now += 6 * 60 * 60 * 1000
        restarted.refresh()
        assertEquals(listOf(1, 4, 2, 3, 1, 4), requests)
    }
    @Test fun changingLineRechecksSelectedShuntAndRejectsOldResponses() = runTest {
        val line = MutableStateFlow("a")
        val calls = mutableListOf<String>()
        val store = object : RemoteConfigStore {
            override fun <T> get(key: String, type: Type): T? = null
            override fun <T> set(key: String, value: T) = true
        }
        val manager = RemoteConfigManager(RemoteSettingFetch { id ->
            val target = line.value
            calls += "$target:$id"
            if (target == "b") line.value = "c"
            if (target == "c") NetWorkResult.Error("offline")
            else NetWorkResult.Success(RemoteSetting("$target.test"))
        }, store, line, backgroundScope)
        manager.select(3)
        line.value = "b"
        yield()
        assertEquals("a.test", manager.remoteImageHost.value)
        line.value = "d"
        yield()
        assertEquals("d.test", manager.remoteImageHost.value)
        assertEquals(listOf("a:3", "b:3", "c:3", "d:3"), calls)
    }
}

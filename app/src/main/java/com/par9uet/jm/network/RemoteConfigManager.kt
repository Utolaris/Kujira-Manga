package com.par9uet.jm.network

import com.google.gson.reflect.TypeToken
import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.storage.RemoteConfigPreferences
import com.par9uet.jm.storage.SecureStorage
import com.par9uet.jm.storage.StorageReadResult
import com.par9uet.jm.storage.StorageWriteResult
import com.par9uet.jm.utils.log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Persistence seam so RemoteConfigManager is testable without Android SecureStorage. */
interface RemoteConfigStore {
    fun <T> get(key: String, type: java.lang.reflect.Type): T?
    fun <T> set(key: String, value: T): Boolean
}

class SecureRemoteConfigStore(
    private val secureStorage: SecureStorage,
) : RemoteConfigStore {
    override fun <T> get(key: String, type: java.lang.reflect.Type): T? =
        when (val result = secureStorage.get<T>(key, type)) {
            is StorageReadResult.Success -> result.value
            is StorageReadResult.Missing,
            is StorageReadResult.Corrupted,
            is StorageReadResult.TemporaryUnavailable,
            -> null
        }

    override fun <T> set(key: String, value: T): Boolean =
        secureStorage.set(key, value) == StorageWriteResult.Success
}

/** Fetch port so this manager never depends on the repository/retrofit layers. */
fun interface RemoteSettingFetch {
    suspend fun fetch(sourceId: Int): NetWorkResult<RemoteSetting>
}

/** Persist the selected shunt and its resolved CDN together. */
class RemoteConfigManager(
    private val remoteSettingFetch: RemoteSettingFetch,
    private val store: RemoteConfigStore,
    private val endpoint: StateFlow<String>,
    scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) : RemoteConfigPreferences {
    companion object {
        private const val CONFIG_TTL = 6L * 60 * 60 * 1000
        private const val STORAGE_KEY = "remoteSetting"
    }

    private val refreshMutex = Mutex()
    private val _config = MutableStateFlow(loadCachedConfig() ?: RemoteSetting())
    val config = _config.asStateFlow()
    private val _remoteImageHost = MutableStateFlow(config.value.imgHost)
    override val remoteImageHost = _remoteImageHost.asStateFlow()

    init {
        // Startup owns the initial refresh. Subscribe synchronously so the first manual change is never lost.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            endpoint.drop(1).collect { refresh() }
        }
    }

    private fun isFresh(setting: RemoteSetting): Boolean =
        setting.apiEndpoint == endpoint.value && setting.updatedAt?.let { now() - it in 0 until CONFIG_TTL } == true

    suspend fun refresh() = refreshMutex.withLock {
        val current = config.value
        if (isFresh(current)) return@withLock
        val result = resolve(current.sourceId)
        if (result is NetWorkResult.Error) log("获取图源失败，继续使用本地缓存：" + result.message)
    }

    suspend fun select(sourceId: Int): NetWorkResult<Unit> = refreshMutex.withLock {
        val current = config.value
        if (sourceId == current.sourceId && isFresh(current)) return@withLock NetWorkResult.Success(Unit)
        resolve(sourceId)
    }

    private suspend fun resolve(sourceId: Int): NetWorkResult<Unit> {
        val requestedEndpoint = endpoint.value
        val setting = when (val result = remoteSettingFetch.fetch(sourceId)) {
            is NetWorkResult.Error -> return result
            is NetWorkResult.Success -> result.data
        }
        if (requestedEndpoint != endpoint.value) return NetWorkResult.Error("API 线路已更改，请重试")
        if (setting.imgHost.isBlank() ||
            (setting.sources.isNotEmpty() && setting.sources.none { it.id == sourceId })
        ) return NetWorkResult.Error("图源不可用，请选择其他图源")
        val next = setting.copy(
            sourceId = sourceId,
            sources = setting.sources.ifEmpty { config.value.sources },
            updatedAt = now(),
            apiEndpoint = requestedEndpoint,
        )
        if (!store.set(STORAGE_KEY, next)) return NetWorkResult.Error("图源保存失败，请重试")
        _remoteImageHost.value = next.imgHost
        _config.value = next
        return NetWorkResult.Success(Unit)
    }

    private fun loadCachedConfig(): RemoteSetting? {
        return runCatching {
            store.get<RemoteSetting>(
                STORAGE_KEY,
                object : TypeToken<RemoteSetting>() {}.type,
            )
        }.getOrNull()?.takeIf { it.imgHost.isNotBlank() && it.sourceId > 0 }
    }
}

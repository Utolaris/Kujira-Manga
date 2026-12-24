package com.par9uet.jm.image

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One server-selected CDN for reader, download and Coil. No probes or failure-driven failover. */
internal class FixedImageSource(
    private val configured: StateFlow<String>,
    scope: CoroutineScope,
) {
    private val generation = MutableStateFlow(0L)
    val networkGeneration: StateFlow<Long> = generation

    init {
        var previous = configured.value
        scope.launch {
            configured.collect { host ->
                if (host != previous) {
                    previous = host
                    onNetworkChanged()
                }
            }
        }
    }

    val host: String get() = normalizeJmImageHost(configured.value) ?: JM_IMAGE_HOSTS.first()

    @Volatile
    var latencyMillis: Long? = null
        private set

    @Synchronized
    fun onNetworkChanged() {
        latencyMillis = null
        generation.update { it + 1 }
    }

    /** Only SDK page and album URLs are eligible, never local files or arbitrary external images. */
    fun pageUrl(original: String): String {
        val url = original.toHttpUrlOrNull() ?: return original
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !isJmImageHost(url.host) || !isJmImagePathAllowed(url.encodedPath)
        ) return original
        return url.newBuilder().host(host).port(443).build().toString()
    }

    // Passive reader timing controls prefetch only; it never changes the source.
    @Synchronized
    fun recordLatencySample(rawHost: String?, ttfbMillis: Long) {
        if (ttfbMillis > 0 && normalizeJmImageHost(rawHost) == host) {
            latencyMillis = latencyMillis?.let { (it + ttfbMillis) / 2 } ?: ttfbMillis
        }
    }
}

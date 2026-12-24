package com.par9uet.jm.coil

import com.par9uet.jm.image.FixedImageSource
import kotlinx.coroutines.flow.StateFlow
import com.par9uet.jm.image.isJmImageHost
import com.par9uet.jm.image.normalizeJmImageHost
import com.par9uet.jm.core.network.isJmCommentEmojiPath
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl

/** Coil and Reader share the same image source policy. */
class CoverImageHostResolver internal constructor(
    val networkGeneration: StateFlow<Long>,
    private val selectedHost: () -> String,
) {
    internal constructor(source: FixedImageSource) : this(source.networkGeneration, source::host)

    fun coverUrl(comicId: Int): String = buildJmCoverUrl(selectedHost(), comicId)

    internal fun commentEmojiUrl(path: String): String? =
        if (isJmCommentEmojiPath(path)) "https://" + selectedHost() + path else null

    fun articleUrl(rawUrl: String, remoteHost: String?): String? {
        val url = rawUrl.toHttpUrlOrNull() ?: return null
        if (!isJmArticleImage(url, remoteHost)) return rawUrl
        return url.newBuilder().scheme("https").port(443).host(selectedHost()).build().toString()
    }

    fun articleCacheKey(rawUrl: String, remoteHost: String?): String {
        val url = rawUrl.toHttpUrlOrNull()
        if (url != null && isJmArticleImage(url, remoteHost)) {
            val id = Regex("^/media/albums/([1-9]\\d*)_3x4\\.jpg$")
                .matchEntire(url.encodedPath)?.groupValues?.get(1)?.toIntOrNull()
            if (id != null) return jmCoverCacheKey(id)
        }
        return "jm-article-$rawUrl"
    }

    private fun isJmArticleImage(url: HttpUrl, remoteHost: String?): Boolean {
        val jmHost = url.host == normalizeJmImageHost(remoteHost) || isJmImageHost(url.host)
        val imagePath = url.encodedPath.startsWith("/media/albums/") ||
            url.encodedPath.startsWith("/media/photos/") ||
            url.encodedPath.startsWith("/static/resources/images/") ||
            url.encodedPath.startsWith("/media/blogs/")
        return jmHost && imagePath
    }
}

internal fun buildJmCoverUrl(host: String, comicId: Int): String =
    "https://$host/media/albums/${comicId}_3x4.jpg"

internal fun jmCoverCacheKey(comicId: Int): String = "jm-cover-$comicId"

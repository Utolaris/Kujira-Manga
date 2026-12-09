package com.par9uet.jm.coil

import coil.disk.DiskCache
import com.par9uet.jm.core.network.isJmCommentEmojiPath
import okhttp3.Interceptor
import okio.BufferedSource
import okio.buffer
import okio.ByteString.Companion.decodeHex
import java.io.IOException

internal class InvalidImagePayloadException : IOException("Unsupported image payload")

private val pngSignature = "89504e470d0a1a0a".decodeHex()
private val jpegSignature = "ffd8ff".decodeHex()
private val gifSignature = "47494638".decodeHex()
private val riffSignature = "52494646".decodeHex()
private val webpSignature = "57454250".decodeHex()
private val coverPath = Regex("/media/albums/[1-9][0-9]*_3x4\\.jpg")

internal fun requireJmImagePayload(source: BufferedSource, emoji: Boolean) {
    if (source.rangeEquals(0, pngSignature)) {
        if (!emoji) return
        // Verify the IHDR and bound size before handing a small inline asset to the decoder.
        if (source.request(24)) {
            val header = source.peek()
            header.skip(8)
            val headerLength = header.readInt()
            val headerType = header.readUtf8(4)
            val width = header.readInt()
            val height = header.readInt()
            if (headerLength == 13 && headerType == "IHDR" && width in 1..256 && height in 1..256 &&
                !source.request(256L * 1024)
            ) return
        }
    } else if (!emoji && (
            source.rangeEquals(0, jpegSignature) ||
            source.rangeEquals(0, gifSignature) ||
            (source.rangeEquals(0, riffSignature) && source.rangeEquals(8, webpSignature))
        )
    ) {
        return
    }
    throw InvalidImagePayloadException()
}

/** Check successful responses before Coil can commit bytes under the shared cover key. */
internal val validateJmImageResponse = Interceptor { chain ->
    val request = chain.request()
    val path = request.url.encodedPath
    val emoji = isJmCommentEmojiPath(path)
    val response = chain.proceed(request)
    if (response.isSuccessful && (emoji || coverPath.matches(path))) {
        try {
            requireJmImagePayload(response.body.source(), emoji)
        } catch (error: Exception) {
            response.close()
            throw error
        }
    }
    response
}

/** Emoji URLs are derived from trusted JM hosts; redirects cannot change their origin or asset. */
internal val restrictCommentEmojiRedirects = Interceptor { chain ->
    val original = chain.call().request().url
    val url = chain.request().url
    if (isJmCommentEmojiPath(original.encodedPath) && url != original) {
        throw InvalidImagePayloadException()
    }
    chain.proceed(chain.request())
}

/** Evict legacy empty/error responses before Coil can satisfy a new mirror from the same entry. */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal fun DiskCache.hasValidSharedCover(key: String): Boolean =
    openSnapshot(key)?.use { snapshot ->
        try {
            fileSystem.source(snapshot.data).buffer().use { requireJmImagePayload(it, emoji = false) }
            true
        } catch (_: InvalidImagePayloadException) {
            // Keep this snapshot open during invalidation so a concurrent replacement cannot be deleted.
            remove(key)
            false
        }
    } ?: false

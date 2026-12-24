package com.par9uet.jm.cover.coordinator

import coil.decode.DataSource
import com.par9uet.jm.BuildConfig
import com.par9uet.jm.coil.CoverImageHostResolver
import com.par9uet.jm.image.ImageHostFailureKind
import com.par9uet.jm.image.classifyImageHostFailure
import com.par9uet.jm.image.normalizeJmImageHost
import com.par9uet.jm.utils.log

/** One source per request. Stale callbacks must not clear the current image. */
internal class ImageCandidates private constructor(
    val url: String?,
    private val comicId: Int? = null,
) {
    fun loaded(candidate: String, source: DataSource) {
        if (candidate != url) return
        if (BuildConfig.DEBUG && comicId != null) {
            log("CoverImage", "JM$comicId loaded from ${normalizeJmImageHost(candidate)} ($source)")
        }
    }

    fun failed(candidate: String?, error: Throwable): ImageCandidates {
        if (candidate == null || candidate != url) return this
        val kind = classifyImageHostFailure(error)
        if (kind == ImageHostFailureKind.CANCELLED) return this
        if (BuildConfig.DEBUG && comicId != null) {
            log("CoverImage", "JM$comicId failed: $kind")
        }
        return ImageCandidates(null, comicId)
    }

    companion object {
        fun cover(resolver: CoverImageHostResolver, comicId: Int) =
            ImageCandidates(resolver.coverUrl(comicId), comicId)

        fun article(resolver: CoverImageHostResolver, url: String, host: String?) =
            ImageCandidates(resolver.articleUrl(url, host))

        fun emoji(resolver: CoverImageHostResolver, path: String) =
            ImageCandidates(resolver.commentEmojiUrl(path))
    }
}

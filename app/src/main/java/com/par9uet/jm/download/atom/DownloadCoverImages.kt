package com.par9uet.jm.download.atom

import android.content.Context
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.ImageResult
import com.par9uet.jm.network.TrafficPriority

fun interface DownloadCoverImages {
    suspend fun load(url: String, cacheKey: String): ImageResult
}

class CoilDownloadCoverImages(
    private val context: Context,
    private val imageLoaderProvider: () -> ImageLoader,
) : DownloadCoverImages {
    override suspend fun load(url: String, cacheKey: String): ImageResult {
        val request = ImageRequest.Builder(context)
            .data(url)
            .tag(TrafficPriority::class.java, TrafficPriority.BACKGROUND)
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .allowHardware(false)
            .build()
        return imageLoaderProvider().execute(request)
    }
}

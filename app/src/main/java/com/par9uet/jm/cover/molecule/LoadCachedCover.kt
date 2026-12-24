package com.par9uet.jm.cover.molecule

import android.content.Context
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.par9uet.jm.coil.CoverWorkGate
import com.par9uet.jm.coil.CoverWorkGateParameter
import com.par9uet.jm.coil.jmCoverCacheKey
import com.par9uet.jm.coil.CoverImageHostResolver
import com.par9uet.jm.cover.bucketCoverDimensionPx
import kotlin.math.roundToInt

/** One read-only warm-up session for an idle grid. */
internal class LoadCachedCover(
    private val context: Context,
    private val imageLoader: ImageLoader,
    private val resolver: CoverImageHostResolver,
) {
    private val gate = CoverWorkGate()

    suspend fun load(id: Int, width: Int) {
        val url = resolver.coverUrl(id)
        val cacheKey = jmCoverCacheKey(id)
        // Match the measured 3:4 slot before bucketing either axis. Never warm via network
        // or schedule thumbnail writes that could outlive this idle window.
        imageLoader.execute(
            ImageRequest.Builder(context)
                .data(url)
                .memoryCacheKey(cacheKey)
                .diskCacheKey(cacheKey)
                .diskCachePolicy(CachePolicy.READ_ONLY)
                .networkCachePolicy(CachePolicy.DISABLED)
                .allowRgb565(true)
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .size(bucketCoverDimensionPx(width), bucketCoverDimensionPx((width / 0.75f).roundToInt()))
                .setParameter(CoverWorkGateParameter, gate, memoryCacheKey = null)
                .build()
        )
    }
}

package com.par9uet.jm.cover

/** 向上对齐到离散尺寸桶，避免不同页面间距差几像素导致解码规格抖动或缓存难复用。 */
internal fun bucketCoverDimensionPx(px: Int): Int {
    if (px <= 0) return px
    for (bucket in COVER_DIMENSION_BUCKETS) {
        if (px <= bucket) return bucket
    }
    return px
}

private val COVER_DIMENSION_BUCKETS = intArrayOf(96, 120, 144, 180, 192, 240, 320, 480, 640, 960)

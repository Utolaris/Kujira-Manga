package com.par9uet.jm.reader.coordinator

import com.par9uet.jm.image.FixedImageSource
import com.par9uet.jm.reader.ReaderRemoteObserver

/** Adjust the prefetch window using successful page GETs, without extra probes. */
internal class ReaderRemoteTelemetry(
    private val source: FixedImageSource,
) : ReaderRemoteObserver {
    override fun onResponseHeaders(url: String, elapsedMillis: Long, httpCode: Int) {
        if (httpCode in 200..299) source.recordLatencySample(url, elapsedMillis)
    }
}

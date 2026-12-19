package com.par9uet.jm.core.network

import java.io.InterruptedIOException

@PublishedApi
internal class TrafficPaused(remainingMillis: Long) :
    InterruptedIOException("服务器限制访问，请在 ${1 + (remainingMillis - 1) / 1000} 秒后重试")

@PublishedApi
internal fun Throwable.trafficPause(): TrafficPaused? =
    generateSequence(this) { it.cause }.take(16).filterIsInstance<TrafficPaused>().firstOrNull()

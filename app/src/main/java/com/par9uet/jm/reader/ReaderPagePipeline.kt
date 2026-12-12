package com.par9uet.jm.reader

import kotlinx.coroutines.flow.StateFlow

internal interface ReaderPagePipeline {
    val networkGeneration: StateFlow<Long>
    suspend fun loadVisiblePage(page: ReaderPage): ReaderDecodedPage
    suspend fun prefetchPage(page: ReaderPage)
    suspend fun prefetchPageSource(page: ReaderPage)
    fun adaptivePrefetchPolicy(
        configuredDistance: Int,
        jumpDistance: Int,
        directionStreak: Int,
        pageVelocity: Float,
        turboMode: Boolean,
    ): ReaderPrefetchPolicy
    fun warmImageConnections(page: ReaderPage)
    fun cancelPrefetch(pageKey: ReaderPageKey): Boolean
    fun cancelAllPrefetch()
}

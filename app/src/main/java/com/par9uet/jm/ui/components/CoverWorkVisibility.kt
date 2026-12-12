package com.par9uet.jm.ui.components

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.platform.LocalContext
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.par9uet.jm.coil.CoverWorkGate
import com.par9uet.jm.coil.CoverWorkGateParameter
import com.par9uet.jm.coil.jmCoverCacheKey
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/** Retained pager pages keep their state, but only pages intersecting the viewport load covers. */
internal val LocalCoverWorkActive = compositionLocalOf { true }
internal val LocalCoverInViewport = compositionLocalOf { true }

/**
 * Regular, non-sticky grids lay out a contiguous range, including any full-span rows.
 * Observe layout once per grid. Pixel offsets must never reach per-item snapshot observers.
 */
@Composable
internal fun rememberCoverViewport(state: LazyGridState): State<IntRange> {
    val viewport = remember(state) { mutableStateOf(IntRange.EMPTY) }
    LaunchedEffect(state) {
        snapshotFlow {
            val items = state.layoutInfo.visibleItemsInfo
            if (items.isEmpty()) IntRange.EMPTY else items.first().index..items.last().index
        }.collect { viewport.value = it }
    }
    return viewport
}

@Composable
internal fun CoverViewportItem(
    viewport: State<IntRange>,
    layoutIndex: Int,
    content: @Composable () -> Unit,
) {
    val visible by remember(viewport, layoutIndex) { coverItemVisibility(viewport, layoutIndex) }
    CompositionLocalProvider(LocalCoverInViewport provides visible, content = content)
}

internal fun coverItemVisibility(viewport: State<IntRange>, layoutIndex: Int): State<Boolean> =
    derivedStateOf(structuralEqualityPolicy()) { layoutIndex in viewport.value }

internal fun isCoverPageVisible(page: Int, currentPage: Int, offsetFraction: Float): Boolean =
    kotlin.math.abs(currentPage - page + offsetFraction) < 1f

/** Nearest first, excluding full-span headers/footers and unloaded paging placeholders. */
internal fun coverPrefetchIndices(
    edge: Int,
    columns: Int,
    itemCount: Int,
    backward: Boolean,
): IntProgression {
    val count = (columns * 2).coerceAtMost(18)
    return if (backward) (edge - 1) downTo maxOf(0, edge - count)
    else (edge + 1)..minOf(itemCount - 1, edge + count)
}

internal data class CoverPrefetchWindow(val width: Int, val ids: List<Int>)

internal suspend fun Flow<CoverPrefetchWindow?>.warmGridCovers(load: suspend (Int, Int) -> Unit) {
    collectLatest { window ->
        if (window == null) return@collectLatest
        delay(180L)
        // One structured request at a time. A new gesture cancels both delay and in-flight work.
        for (id in window.ids) load(id, window.width)
    }
}

@Composable
internal fun PrefetchGridCovers(
    gridState: LazyGridState,
    comics: List<Comic?>,
    headerCount: Int = 0,
) {
    val env = LocalCoverPipelineEnvironment.current ?: return
    if (!LocalCoverWorkActive.current || comics.isEmpty()) return
    val remoteHost = LocalRemoteImageHost.current
    val context = LocalContext.current
    val latest by rememberUpdatedState(comics)

    LaunchedEffect(gridState, headerCount, remoteHost, env, context) {
        val gate = CoverWorkGate()
        snapshotFlow {
            if (gridState.isScrollInProgress) return@snapshotFlow null
            val layout = gridState.layoutInfo
            val backward = gridState.lastScrolledBackward
            val visible = layout.visibleItemsInfo
            val edge = (if (backward) visible.firstOrNull() else visible.lastOrNull())
                ?: return@snapshotFlow null
            val items = latest
            val index = edge.index - headerCount
            if (index !in items.indices || edge.size.width <= 0) return@snapshotFlow null
            val indices = coverPrefetchIndices(index, layout.maxSpan, items.size, backward)
            val ids = indices.mapNotNull { items[it]?.coverComicId }.distinct()
            CoverPrefetchWindow(edge.size.width, ids)
        }.warmGridCovers { id, width ->
            val url = env.resolver.coverUrls(id, remoteHost).firstOrNull() ?: return@warmGridCovers
            val cacheKey = jmCoverCacheKey(id)
            // Match the measured 3:4 slot before bucketing either axis. Never warm via network
            // or schedule thumbnail writes that could outlive this idle window.
            env.imageLoader.execute(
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
}

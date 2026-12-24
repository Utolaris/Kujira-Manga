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
import com.par9uet.jm.cover.coordinator.GridCoverPrefetch
import com.par9uet.jm.cover.coordinator.coverPrefetchWindow
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.models.LocalRemoteImageHost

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
        val windows = snapshotFlow {
            if (gridState.isScrollInProgress) return@snapshotFlow null
            val layout = gridState.layoutInfo
            val backward = gridState.lastScrolledBackward
            val visible = layout.visibleItemsInfo
            val edge = (if (backward) visible.firstOrNull() else visible.lastOrNull())
                ?: return@snapshotFlow null
            coverPrefetchWindow(edge.index - headerCount, edge.size.width, layout.maxSpan, backward, latest)
        }
        GridCoverPrefetch(context, env.imageLoader, env.resolver).run(windows)
    }
}

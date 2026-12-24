package com.par9uet.jm.cover.coordinator

import android.content.Context
import coil.ImageLoader
import com.par9uet.jm.coil.CoverImageHostResolver
import com.par9uet.jm.cover.molecule.LoadCachedCover
import com.par9uet.jm.data.models.Comic
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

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

internal fun coverPrefetchWindow(
    edge: Int,
    width: Int,
    columns: Int,
    backward: Boolean,
    items: List<Comic?>,
): CoverPrefetchWindow? {
    if (edge !in items.indices || width <= 0) return null
    val indices = coverPrefetchIndices(edge, columns, items.size, backward)
    return CoverPrefetchWindow(width, indices.mapNotNull { items[it]?.coverComicId }.distinct())
}

internal class GridCoverPrefetch(private val load: suspend (Int, Int) -> Unit) {
    constructor(context: Context, loader: ImageLoader, resolver: CoverImageHostResolver) :
        this(LoadCachedCover(context, loader, resolver)::load)

    suspend fun run(windows: Flow<CoverPrefetchWindow?>) {
        windows.collectLatest { window ->
            if (window == null) return@collectLatest
            delay(180L)
            // One structured request at a time. A new gesture cancels delay and in-flight work.
            for (id in window.ids) load(id, window.width)
        }
    }
}

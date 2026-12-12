package com.par9uet.jm.ui.pagingSource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.contentfilter.filterBlockedTags

data class WeekFilter(
    val categoryId: String? = null,
    val typeId: String? = null,
)

class WeekComicPagingSource(
    private val comicRepository: ComicRepository,
    private val filter: WeekFilter,
    private val blockedTagList: List<String> = listOf(),
) : PagingSource<Int, Comic>() {
    private val pages = RemotePages<Comic> { it.id }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val currentPage = params.key ?: 1
        if (filter.categoryId == null || filter.typeId == null) {
            return LoadResult.Page(
                data = listOf(),
                prevKey = null,
                nextKey = null
            )
        }
        return loadRemotePage({
            comicRepository.getWeekRecommendComicList(currentPage, filter.categoryId, filter.typeId)
        }) { result ->
            pages.page(currentPage, result.items, result.total) { it.filterBlockedTags(blockedTagList) }
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}

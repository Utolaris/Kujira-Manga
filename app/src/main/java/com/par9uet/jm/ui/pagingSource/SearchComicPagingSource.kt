package com.par9uet.jm.ui.pagingSource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicSearchOrderFilter
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.contentfilter.normalizeSearchExcludedTags
import com.par9uet.jm.utils.log
import com.par9uet.jm.utils.logError

data class SearchComicFilter(
    val order: ComicSearchOrderFilter = ComicSearchOrderFilter.NEWEST,
    val searchContent: String = "",
    val excludedTags: List<String> = emptyList(),
    /** 年/月筛选（官方 `y`/`m`）；空串 = 不限。与关键词、排除标签、排序正交，互不覆盖。 */
    val year: String = "",
    val month: String = "",
    /**
     * Bumped by every explicit search so that repeating the same query still reaches the network.
     * The paging source ignores it; it exists only to make `flatMapLatest` create a new Pager.
     * Without it a repeat search was a no-op that left the previous results on screen, with no
     * request made and therefore no error to report.
     */
    val revision: Long = 0L,
) {
    /** Query-level equality, i.e. everything except the reload trigger. */
    fun matchesQuery(other: SearchComicFilter): Boolean =
        order == other.order &&
            searchContent == other.searchContent &&
            excludedTags == other.excludedTags &&
            year == other.year &&
            month == other.month

    /**
     * 视口槽位的查询键，与 [matchesQuery] 同一相等语义。
     * 搜索结果页的滚动位置按查询隔离存储，跨查询往返（搜索→详情→作者搜索→返回）
     * 时能恢复各自上次的位置。
     */
    fun queryKey(): String =
        "$order\u0001$searchContent\u0001${excludedTags.joinToString("\u0002")}\u0001$year\u0001$month"
}

/**
 * 排除标签只通过查询串的 `-tag` 交给服务端过滤，请求返回后不再做本地二次排除。
 * 本地曾对每条结果串行拉 `getComicDetail` 判标签，一页 20 条可多出 4 批详情请求，
 * 是搜索「有时候特别慢」的主因；列表项本身也几乎不带真实标签，本地滤不准。
 */
class SearchComicPagingSource(
    private val comicRepository: ComicRepository,
    private val filter: SearchComicFilter,
    private val onFindSingleComicId: (id: Int?) -> Unit = {}
) : PagingSource<Int, Comic>() {
    private val pages = RemotePages<Comic> { it.id }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val currentPage = params.key ?: 1
        val excludedTags = normalizeSearchExcludedTags(filter.excludedTags)
        val searchQuery = buildSearchQuery(filter.searchContent, excludedTags)
        // 关键词与排除项都为空时**不能发请求**：上游把空 keyword 当成「没有搜索条件」，
        // 返回的是推荐/默认列表。那批数据会被当成搜索结果展示，用户既看不出没搜成，
        // 也拿不到任何错误 —— 静默降级比失败更糟。这里直接失败，让结果页显示错误 + 空列表。
        if (searchQuery.isBlank()) {
            logError("SearchComicPagingSource", "拒绝空关键词请求 page=$currentPage")
            return LoadResult.Error(IllegalArgumentException("没有可搜索的关键词，请重新输入"))
        }
        val tag = "SearchComicPagingSource"
        log(tag, "请求 page=$currentPage order=${filter.order.value} excluded=${excludedTags.size}")
        val result = loadRemotePage({
            comicRepository.getComicList(currentPage, filter.order, searchQuery, filter.year, filter.month)
        }) { response ->
            onFindSingleComicId(response.redirectComicId)
            if (response.redirectComicId != null) {
                LoadResult.Page<Int, Comic>(emptyList(), null, null)
            } else {
                // 搜索短页即结束，即使上游 total 偏大。周推荐和评论优先信任 total。
                pages.page(currentPage, response.items, response.total, stopOnShortPage = true)
            }
        }
        when (result) {
            is LoadResult.Page -> log(tag, "成功 page=$currentPage kept=${result.data.size} last=${result.nextKey == null}")
            is LoadResult.Error -> logError(tag, "失败 page=$currentPage type=${result.throwable.javaClass.simpleName}")
            is LoadResult.Invalid -> Unit
        }
        return result
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null

    private fun buildSearchQuery(searchContent: String, excludedTags: List<String>): String {
        val baseQuery = searchContent.trim().replace(Regex("\\s+"), " ")
        val excludedQuery = excludedTags.joinToString(" ") { tag -> "-$tag" }
        return listOf(baseQuery, excludedQuery)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }
}

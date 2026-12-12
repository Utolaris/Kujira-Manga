package com.par9uet.jm.ui.pagingSource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.Comment
import com.par9uet.jm.data.models.CommentPage

internal class CommentPagingSource(
    private val fetch: suspend (page: Int) -> NetWorkResult<CommentPage>,
) : PagingSource<Int, Comment>() {
    private val pages = RemotePages<Comment> { it.identityKey }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comment> {
        val page = params.key ?: 1
        return loadRemotePage({ fetch(page) }) { pages.page(page, it.items, it.total) }
    }

    override fun getRefreshKey(state: PagingState<Int, Comment>): Int? = null
}

package com.par9uet.jm.ui.pagingSource

import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadResult
import com.par9uet.jm.core.network.NetWorkResult
import kotlinx.coroutines.CancellationException

private const val REMOTE_PAGE_SIZE = 20
internal val remotePagingConfig = PagingConfig(
    pageSize = REMOTE_PAGE_SIZE,
    prefetchDistance = 6,
    initialLoadSize = REMOTE_PAGE_SIZE,
)

/** Paging 不捕获 load 抛出的请求异常。仅转换请求失败，取消与成功回调中的异常保持原义。 */
internal suspend inline fun <R, T : Any> loadRemotePage(
    request: () -> NetWorkResult<R>,
    success: (R) -> LoadResult.Page<Int, T>,
): LoadResult<Int, T> {
    val result = try {
        request()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        return LoadResult.Error(error)
    }
    return when (result) {
        is NetWorkResult.Error -> LoadResult.Error(Exception(result.message))
        is NetWorkResult.Success -> success(result.data)
    }
}

/** 每个 PagingSource 独享去重表。重试原页可再次取到该页条目，页键只看服务端原始条数。 */
internal class RemotePages<T : Any>(private val keyOf: (T) -> Any) {
    private val firstPageByKey = mutableMapOf<Any, Int>()

    fun page(
        number: Int,
        items: List<T>,
        total: Int?,
        stopOnShortPage: Boolean = false,
        filter: (List<T>) -> List<T> = { it },
    ): LoadResult.Page<Int, T> {
        val last = items.isEmpty() ||
            ((stopOnShortPage || total == null) && items.size < REMOTE_PAGE_SIZE) ||
            (total != null && number.toLong() * REMOTE_PAGE_SIZE >= total)
        return LoadResult.Page(
            data = filter(deduplicate(number, items)),
            prevKey = if (number == 1) null else number - 1,
            nextKey = if (last) null else number + 1,
        )
    }

    @Synchronized
    private fun deduplicate(page: Int, items: List<T>): List<T> {
        val keysInPage = hashSetOf<Any>()
        return items.filter { item ->
            val key = keyOf(item)
            firstPageByKey.getOrPut(key) { page } == page && keysInPage.add(key)
        }
    }
}

package com.par9uet.jm.repository.impl

import com.par9uet.jm.core.concurrent.SharedReads
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.map
import com.par9uet.jm.data.comic.ComicEmbeddedDataSource
import com.par9uet.jm.data.comic.NetworkHomeDataSource
import com.par9uet.jm.data.comic.mapper.toActionResult
import com.par9uet.jm.data.comic.mapper.toComic
import com.par9uet.jm.data.comic.mapper.toComicPage
import com.par9uet.jm.data.comic.mapper.toComicPageList
import com.par9uet.jm.data.comic.mapper.toComicSearchPage
import com.par9uet.jm.data.comic.mapper.toCommentPage
import com.par9uet.jm.data.comic.mapper.toHomeComicSwiperItem
import com.par9uet.jm.data.comic.mapper.toWeekData
import com.par9uet.jm.data.models.ActionResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicPage
import com.par9uet.jm.data.models.ComicPageList
import com.par9uet.jm.data.models.ComicSearchOrderFilter
import com.par9uet.jm.data.models.ComicSearchPage
import com.par9uet.jm.data.models.CommentPage
import com.par9uet.jm.data.models.HomeComicSwiperItem
import com.par9uet.jm.data.models.WeekData
import com.par9uet.jm.repository.ComicRepository

/**
 * Embedded is the canonical JM business backend. The network data source is an explicit,
 * optional Home recommendation exception and never participates in normal business routing.
 *
 * wire DTO 在这一层就地映射成领域类型后返回，`retrofit/model` 不再越过本类。
 */
class ComicRepositoryImpl(
    private val networkHomeDataSource: NetworkHomeDataSource,
    private val embeddedDataSource: ComicEmbeddedDataSource,
    private val readScope: () -> Pair<Long, String?> = { 0L to null },
    private val chapterScope: () -> Pair<Long, String?> = readScope,
) : ComicRepository {
    private data class Key(val scope: Pair<Long, String?>, val parameters: List<Any>)
    private fun key(vararg parameters: Any) = Key(readScope(), parameters.toList())
    private val details = SharedReads<Key, NetWorkResult<Comic>>(ttlMillis = 30_000) { it is NetWorkResult.Success }
    private val chapters = SharedReads<Key, NetWorkResult<ComicPageList>>()
    private val searches = SharedReads<Key, NetWorkResult<ComicSearchPage>>()
    private val weekly = SharedReads<Key, NetWorkResult<ComicPage>>()
    private val comments = SharedReads<Key, NetWorkResult<CommentPage>>()
    private val categories = SharedReads<Key, NetWorkResult<List<Comic>>>()
    private val recommendations = SharedReads<Key, NetWorkResult<List<HomeComicSwiperItem>>>()

    override suspend fun getComicDetail(id: Int): NetWorkResult<Comic> =
        details.read(key(id)) {
            embeddedDataSource.getComicDetail(id).map { it.toComic() }
        }

    override suspend fun collectComic(id: Int): NetWorkResult<Unit> =
        embeddedDataSource.collectComic(id).map { }

    override suspend fun unCollectComic(id: Int): NetWorkResult<Unit> =
        embeddedDataSource.unCollectComic(id).map { }

    override suspend fun getEmbeddedHomeCategory(
        categoryId: String,
    ): NetWorkResult<List<Comic>> =
        categories.read(key(categoryId)) {
            embeddedDataSource.getHomeCategory(categoryId).map { items -> items.map { it.toComic() } }
        }

    override suspend fun getNetworkHomePage(): NetWorkResult<List<HomeComicSwiperItem>> =
        recommendations.read(key()) {
            networkHomeDataSource.getHomePage().map { items ->
                // Library and novels are separate products, not comic albums. Drop before mapping.
                items.filterNot { it.id == "1001" || it.id == "1002" }.map { it.toHomeComicSwiperItem() }
            }
        }

    override suspend fun getComicPicList(id: Int): NetWorkResult<ComicPageList> =
        chapters.read(Key(chapterScope(), listOf(id))) {
            embeddedDataSource.getComicPicList(id).map { it.toComicPageList() }
        }

    override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray? =
        embeddedDataSource.downloadImageBytes(comicId, imageIndex)

    override suspend fun getComicList(
        page: Int,
        order: ComicSearchOrderFilter,
        searchContent: String,
        year: String,
        month: String,
    ): NetWorkResult<ComicSearchPage> =
        searches.read(key(page, order, searchContent, year, month)) {
            embeddedDataSource.getComicList(page, order, searchContent, year, month)
                .map { it.toComicSearchPage() }
        }

    override suspend fun getWeekData(): NetWorkResult<WeekData> =
        embeddedDataSource.getWeekData().map { it.toWeekData() }

    override suspend fun getWeekRecommendComicList(
        page: Int,
        categoryId: String,
        typeId: String,
    ): NetWorkResult<ComicPage> =
        weekly.read(key(page, categoryId, typeId)) {
            embeddedDataSource.getWeekRecommendComicList(page, categoryId, typeId)
                .map { it.toComicPage() }
        }

    override suspend fun getCommentList(
        page: Int,
        comicId: Int,
    ): NetWorkResult<CommentPage> =
        comments.read(key(page, comicId)) {
            embeddedDataSource.getCommentList(page, comicId).map { it.toCommentPage() }
        }

    override suspend fun comment(
        content: String,
        comicId: Int,
        commentId: Int?,
    ): NetWorkResult<ActionResult> =
        embeddedDataSource.comment(content, comicId, commentId).map { it.toActionResult() }
}

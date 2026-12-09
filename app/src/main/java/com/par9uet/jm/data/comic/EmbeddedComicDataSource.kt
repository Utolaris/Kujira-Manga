package com.par9uet.jm.data.comic

import com.par9uet.jm.data.comic.mapper.toCommentListItem
import com.par9uet.jm.data.comic.mapper.toComicDetailResponse
import com.par9uet.jm.data.comic.mapper.toComicListResponse
import com.par9uet.jm.data.comic.mapper.toHomeListItem
import com.par9uet.jm.data.models.ComicSearchOrderFilter
import com.par9uet.jm.core.BaseRepository
import com.par9uet.jm.network.AuthenticatedEmbeddedClient
import com.par9uet.jm.network.DeviceWebViewUserAgent
import com.par9uet.jm.network.EmbeddedClientManager
import com.par9uet.jm.network.EmbeddedRequestControlScope
import com.par9uet.jm.network.EmbeddedSearchDate
import com.par9uet.jm.network.EmbeddedSearchDateScope
import com.par9uet.jm.retrofit.model.CollectComicResponse
import com.par9uet.jm.retrofit.model.ComicDetailResponse
import com.par9uet.jm.retrofit.model.ComicListResponse
import com.par9uet.jm.retrofit.model.ComicPicListResponse
import com.par9uet.jm.retrofit.model.CommentComicResponse
import com.par9uet.jm.retrofit.model.CommentListResponse
import com.par9uet.jm.retrofit.model.HomeSwiperComicListItemResponse
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.retrofit.model.WeekRecommendComicResponse
import com.par9uet.jm.retrofit.model.WeekResponse
import com.par9uet.jm.utils.log
import com.par9uet.jm.utils.logError
import io.github.jukomu.jmcomic.api.enums.Category
import io.github.jukomu.jmcomic.api.enums.FavoriteFolderType
import io.github.jukomu.jmcomic.api.enums.ForumMode
import io.github.jukomu.jmcomic.api.enums.OrderBy
import io.github.jukomu.jmcomic.api.enums.SearchMainTag
import io.github.jukomu.jmcomic.api.enums.TimeOption
import io.github.jukomu.jmcomic.api.model.ForumQuery
import io.github.jukomu.jmcomic.api.model.JmImage
import io.github.jukomu.jmcomic.api.model.SearchQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

interface ComicEmbeddedDataSource {
    suspend fun getComicDetail(id: Int): NetWorkResult<ComicDetailResponse>
    suspend fun collectComic(id: Int): NetWorkResult<CollectComicResponse>
    suspend fun unCollectComic(id: Int): NetWorkResult<CollectComicResponse>
    suspend fun getHomeCategory(
        categoryId: String,
    ): NetWorkResult<List<HomeSwiperComicListItemResponse.ListItem>>

    suspend fun getComicPicList(id: Int): NetWorkResult<ComicPicListResponse>
    suspend fun getComicList(
        page: Int,
        order: ComicSearchOrderFilter,
        searchContent: String,
        year: String = "",
        month: String = "",
    ): NetWorkResult<ComicListResponse>

    suspend fun getWeekData(): NetWorkResult<WeekResponse>
    suspend fun getWeekRecommendComicList(
        page: Int,
        categoryId: String,
        typeId: String,
    ): NetWorkResult<WeekRecommendComicResponse>

    suspend fun getCommentList(page: Int, comicId: Int): NetWorkResult<CommentListResponse>
    suspend fun comment(
        content: String,
        comicId: Int,
        commentId: Int?,
    ): NetWorkResult<CommentComicResponse>

    suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit>
    suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit>
    suspend fun renameFavoriteFolder(folderId: String, newName: String): NetWorkResult<Unit>
    suspend fun moveComicToFolder(comicId: Int, folderId: String): NetWorkResult<Unit>
    suspend fun getComicIdsByTag(tagName: String, maxPages: Int): Set<Int>
    suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray?
}

class EmbeddedComicDataSource(
    private val embeddedClientManager: EmbeddedClientManager,
    private val authenticatedEmbeddedClient: AuthenticatedEmbeddedClient,
    private val dohManager: com.par9uet.jm.network.DohManager,
    private val connectionPool: okhttp3.ConnectionPool,
) : BaseRepository(), ComicEmbeddedDataSource {
    companion object {
        private const val IMAGE_CACHE_MAX = 32
        private const val PIC_LIST_CACHE_MAX = 32
        private const val PIC_LIST_CACHE_TTL_MS = 3L * 60L * 1_000L
        private const val PIC_LIST_TOTAL_BUDGET_MS = 25_000L
        private const val PREFERRED_ALTERNATE_HEADSTART_MS = 1_500L
        private const val PRIMARY_HEDGE_DELAY_MS = 3_000L
        /** Stream-time hard cap for fallback image bytes (matches reader source limit). */
        private const val FALLBACK_IMAGE_MAX_BYTES = 40L * 1024L * 1024L
        private val imageCache: MutableMap<Int, List<JmImage>> =
            object : LinkedHashMap<Int, List<JmImage>>(IMAGE_CACHE_MAX, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<JmImage>>): Boolean =
                    size > IMAGE_CACHE_MAX
            }
    }

    private data class PicListCacheKey(
        val id: Int,
        val sessionGeneration: Long,
        val language: String?,
    )

    private data class PicListCacheEntry(
        val response: ComicPicListResponse,
        val images: List<JmImage>,
        val expiresAtMillis: Long,
    )

    private val picListCache: MutableMap<PicListCacheKey, PicListCacheEntry> =
        object : LinkedHashMap<PicListCacheKey, PicListCacheEntry>(PIC_LIST_CACHE_MAX, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PicListCacheKey, PicListCacheEntry>): Boolean =
                size > PIC_LIST_CACHE_MAX
        }

    private val cleanHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(dohManager)
            .connectionPool(connectionPool)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    override suspend fun getComicDetail(id: Int): NetWorkResult<ComicDetailResponse> =
        safeEmbeddedCall("内置 API 获取漫画详情失败") {
            embeddedClientManager.getAlbum(id.toString()).toComicDetailResponse()
        }

    override suspend fun collectComic(id: Int): NetWorkResult<CollectComicResponse> =
        safeEmbeddedCall("内置 API 收藏失败") {
            authenticatedEmbeddedClient.withClient { client ->
                client.toggleAlbumFavorite(id.toString(), "0")
            }
            CollectComicResponse(msg = "success", status = "ok", type = "collect")
        }

    override suspend fun unCollectComic(id: Int): NetWorkResult<CollectComicResponse> =
        safeEmbeddedCall("内置 API 取消收藏失败") {
            authenticatedEmbeddedClient.withClient { client ->
                client.toggleAlbumFavorite(id.toString(), "0")
            }
            CollectComicResponse(msg = "success", status = "ok", type = "uncollect")
        }

    override suspend fun getHomeCategory(
        categoryId: String,
    ): NetWorkResult<List<HomeSwiperComicListItemResponse.ListItem>> =
        safeEmbeddedCall("内置 API 获取首页分类失败") {
            val client = getEmbeddedClient()
            when (categoryId) {
                "builtin_latest" ->
                    client.getLatest(1).content().orEmpty().map { it.toHomeListItem() }

                "builtin_week_hot" ->
                    client.getCategories(
                        SearchQuery.Builder()
                            .orderBy(OrderBy.MOST_VIEWED).time(TimeOption.WEEK).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_month_hot" ->
                    client.getCategories(
                        SearchQuery.Builder()
                            .orderBy(OrderBy.MOST_VIEWED).time(TimeOption.MONTH).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_most_liked" ->
                    client.getCategories(
                        SearchQuery.Builder()
                            .orderBy(OrderBy.MOST_LIKED).time(TimeOption.ALL).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_random" ->
                    client.getRandomRecommend().orEmpty().map { it.toHomeListItem() }

                "builtin_doujin" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.DOUJIN).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_single" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.SINGLE).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_short" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.SHORT).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_korean" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.KOREAN).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_american" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.AMERICAN).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_cosplay" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.COSPLAY).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_3d" ->
                    client.getCategories(
                        SearchQuery.Builder().category(Category.IMAGE_3D).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                "builtin_most_images" ->
                    client.getCategories(
                        SearchQuery.Builder()
                            .orderBy(OrderBy.MOST_IMAGES).time(TimeOption.ALL).page(1).build()
                    ).content().orEmpty().map { it.toHomeListItem() }

                else -> throw IllegalArgumentException("未知首页分类: $categoryId")
            }
        }

    private data class ResolvedPicListPayload(
        val response: ComicPicListResponse,
        val images: List<JmImage>,
    )

    override suspend fun getComicPicList(id: Int): NetWorkResult<ComicPicListResponse> =
        withContext(Dispatchers.IO) {
            try {
                val requestGeneration = embeddedClientManager.currentSessionGeneration()
                val requestLanguage = embeddedClientManager.currentLanguage()
                val cacheKey = PicListCacheKey(id, requestGeneration, requestLanguage)
                val now = System.currentTimeMillis()
                synchronized(picListCache) {
                    val cached = picListCache[cacheKey]
                    if (cached != null) {
                        if (cached.expiresAtMillis > now) {
                            synchronized(imageCache) { imageCache[id] = cached.images }
                            return@withContext NetWorkResult.Success(cached.response)
                        }
                        picListCache.remove(cacheKey)
                    }
                }

                val triedAlternateHosts = java.util.Collections.synchronizedSet(linkedSetOf<String>())
                val resolved = resolveComicPicListWithBudget(
                    hasPreferredAlternate = embeddedClientManager.hasPreferredAlternateContentHost(),
                    totalBudgetMs = PIC_LIST_TOTAL_BUDGET_MS,
                    preferredHeadstartMs = PREFERRED_ALTERNATE_HEADSTART_MS,
                    primaryHedgeDelayMs = PRIMARY_HEDGE_DELAY_MS,
                    fetchAlternate = { maxHosts, budgetMs ->
                        embeddedClientManager.fetchComicReadFromAlternateDomains(
                            id = id.toString(),
                            markCurrentHostBroken = maxHosts == Int.MAX_VALUE,
                            excludedHosts = triedAlternateHosts,
                            maxHosts = maxHosts,
                            totalBudgetMs = minOf(budgetMs, EmbeddedClientManager.CONTENT_FALLBACK_TOTAL_BUDGET_MS),
                        )?.takeIf { it.images.isNotEmpty() }?.let { fallback ->
                            ResolvedPicListPayload(
                                response = buildComicPicListResponse(
                                    id = id,
                                    photoAlbumId = fallback.albumId,
                                    photoScrambleId = fallback.scrambleId,
                                    images = fallback.images,
                                ),
                                images = fallback.images,
                            )
                        }
                    },
                    fetchPrimary = { budgetMs ->
                        fetchPrimaryComicPicList(id, budgetMs)
                    },
                )
                if (resolved == null) {
                    return@withContext NetWorkResult.Error("内置 API 未返回图片列表")
                }
                synchronized(imageCache) { imageCache[id] = resolved.images }
                if (
                    embeddedClientManager.currentSessionGeneration() == requestGeneration &&
                    embeddedClientManager.currentLanguage() == requestLanguage
                ) {
                    synchronized(picListCache) {
                        picListCache[cacheKey] = PicListCacheEntry(
                            response = resolved.response,
                            images = resolved.images,
                            expiresAtMillis = System.currentTimeMillis() + PIC_LIST_CACHE_TTL_MS,
                        )
                    }
                }
                NetWorkResult.Success(resolved.response)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NetWorkResult.Error("内置 API 获取图片列表失败：${e.message ?: "未知错误"}")
            }
        }

    private suspend fun fetchPrimaryComicPicList(
        id: Int,
        budgetMs: Long,
    ): ResolvedPicListPayload? {
        return try {
            EmbeddedRequestControlScope.execute(budgetMs) {
                val client = getEmbeddedClient()
                val photo = try {
                    embeddedClientManager.getPhoto(id.toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (EmbeddedRequestControlScope.isStopped()) return@execute null
                val images = photo?.images().orEmpty().ifEmpty {
                    client.getComicRead(id.toString()).images().orEmpty()
                }
                if (images.isEmpty()) return@execute null
                ResolvedPicListPayload(
                    response = buildComicPicListResponse(
                        id = id,
                        photoAlbumId = photo?.albumId(),
                        photoScrambleId = photo?.scrambleId(),
                        images = images,
                    ),
                    images = images,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun getComicList(
        page: Int,
        order: ComicSearchOrderFilter,
        searchContent: String,
        year: String,
        month: String,
    ): NetWorkResult<ComicListResponse> = safeEmbeddedCall("内置 API 搜索漫画失败") {
        withEmbeddedClient { client ->
            val query = SearchQuery.Builder()
                .text(searchContent)
                .page(page)
                .orderBy(order.toEmbeddedOrderBy())
                .build()
            // SDK 的 SearchQuery 没有 y/m；在 search() 调用期间注入，由拦截器补到 /search 上。
            EmbeddedSearchDateScope.withDate(EmbeddedSearchDate(year = year, month = month)) {
                client.search(query)
            }.toComicListResponse(searchContent)
        }
    }

    override suspend fun getWeekData(): NetWorkResult<WeekResponse> =
        safeEmbeddedCall("内置 API 获取周刊数据失败") {
            withEmbeddedClient { client ->
                val picks = client.getWeeklyPicksList()
                WeekResponse(
                    categories = picks.categories.map { category ->
                        WeekResponse.CategoryItem(
                            id = category.id(),
                            time = category.time(),
                            title = category.title(),
                        )
                    },
                    type = picks.type.map { type ->
                        WeekResponse.TypeItem(id = type.id(), title = type.title())
                    },
                )
            }
        }

    override suspend fun getWeekRecommendComicList(
        page: Int,
        categoryId: String,
        typeId: String,
    ): NetWorkResult<WeekRecommendComicResponse> =
        safeEmbeddedCall("内置 API 获取周刊详情失败") {
            withEmbeddedClient { client ->
                val detail = client.getWeeklyPicksDetail(categoryId)
                WeekRecommendComicResponse(
                    total = detail.list.size,
                    list = detail.list.map { albumMeta ->
                        WeekRecommendComicResponse.ListItem(
                            id = albumMeta.id(),
                            author = albumMeta.authors().joinToString(", "),
                            description = albumMeta.description(),
                            name = albumMeta.title(),
                            image = albumMeta.image() ?: "",
                            category = WeekRecommendComicResponse.ListItem.Category(
                                id = albumMeta.category()?.id(),
                                title = albumMeta.category()?.title(),
                            ),
                            category_sub = WeekRecommendComicResponse.ListItem.Category(
                                id = albumMeta.subCategory()?.id(),
                                title = albumMeta.subCategory()?.title(),
                            ),
                            is_favorite = false,
                            update_at = 0,
                        )
                    },
                )
            }
        }

    override suspend fun getCommentList(
        page: Int,
        comicId: Int,
    ): NetWorkResult<CommentListResponse> =
        safeEmbeddedCall("内置 API 获取评论列表失败") {
            withEmbeddedClient { client ->
                val query = ForumQuery.album(comicId.toString())
                    .mode(ForumMode.ALL)
                    .page(page)
                    .build()
                val commentList = client.getComments(query)
                CommentListResponse(
                    list = commentList.list.map { it.toCommentListItem() },
                    total = commentList.total.toString(),
                )
            }
        }

    override suspend fun comment(
        content: String,
        comicId: Int,
        commentId: Int?,
    ): NetWorkResult<CommentComicResponse> = safeEmbeddedCall("内置 API 评论失败") {
        // Upstream 1.1.8 throws after a successful POST when a restored session has no
        // in-memory username; withClient maps that exact failure to success (null result).
        authenticatedEmbeddedClient.withClient { client ->
            if (commentId != null) {
                client.replyToComment(comicId.toString(), content, commentId.toString())
            } else {
                client.postComment(comicId.toString(), content)
            }
        }
        CommentComicResponse(
            msg = "success",
            status = "ok",
            aid = comicId,
            cid = 0,
            spoiler = "0",
        )
    }

    override suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit> =
        manageFavoriteFolder(FavoriteFolderType.ADD, "0", name, "创建收藏夹失败")

    override suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit> =
        manageFavoriteFolder(FavoriteFolderType.DELETE, folderId, "", "删除收藏夹失败")

    override suspend fun renameFavoriteFolder(
        folderId: String,
        newName: String,
    ): NetWorkResult<Unit> = manageFavoriteFolder(
        FavoriteFolderType.EDIT,
        folderId,
        newName,
        "重命名收藏夹失败",
    )

    override suspend fun moveComicToFolder(
        comicId: Int,
        folderId: String,
    ): NetWorkResult<Unit> = manageFavoriteFolder(
        FavoriteFolderType.MOVE, folderId, "", "收藏到指定文件夹失败", comicId.toString(),
    )

    override suspend fun getComicIdsByTag(tagName: String, maxPages: Int): Set<Int> {
        if (tagName.isBlank()) return emptySet()
        return withContext(Dispatchers.IO) {
            try {
                val client = getEmbeddedClient()
                val ids = mutableSetOf<Int>()
                for (page in 1..maxPages.coerceAtLeast(1)) {
                    val query = SearchQuery.Builder()
                        .text(tagName)
                        .mainTag(SearchMainTag.TAG)
                        .page(page)
                        .build()
                    val result = try {
                        client.search(query)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logError("EmbeddedComicDataSource", "搜索标签 [$tagName] 第${page}页失败：${e.message}")
                        break
                    }
                    val content = result.content().orEmpty()
                    if (content.isEmpty()) break
                    content.forEach { meta ->
                        meta.id().toIntOrNull()?.let { ids += it }
                    }
                    if (result.totalItems() <= page * 20) break
                    if (page < maxPages) delay(150)
                }
                log("EmbeddedComicDataSource", "标签 [$tagName] 获取到 ${ids.size} 个漫画ID")
                ids
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("EmbeddedComicDataSource", "获取标签 [$tagName] 漫画ID失败：${e.message}")
                emptySet()
            }
        }
    }

    override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray? {
        val image = synchronized(imageCache) { imageCache[comicId]?.getOrNull(imageIndex) } ?: return null
        val imageUrl = fixImageUrl(image.getDownloadUrl())
        return withContext(Dispatchers.IO) {
            try {
                logError("EmbeddedComicDataSource", "下载图片 comicId=$comicId index=$imageIndex URL=$imageUrl")
                cleanHttpClient.newCall(buildImageRequest(imageUrl)).execute().use { response ->
                    if (!response.isSuccessful) {
                        logError(
                            "EmbeddedComicDataSource",
                            "下载图片失败 comicId=$comicId index=$imageIndex: HTTP ${response.code} URL=$imageUrl",
                        )
                        return@withContext null
                    }
                    val body = response.body
                    val declared = body.contentLength()
                    if (declared > FALLBACK_IMAGE_MAX_BYTES) {
                        logError(
                            "EmbeddedComicDataSource",
                            "下载图片过大 comicId=$comicId index=$imageIndex size=$declared",
                        )
                        return@withContext null
                    }
                    // Stream with a hard cap so a huge body cannot OOM before any check.
                    val out = java.io.ByteArrayOutputStream()
                    body.byteStream().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            total += read
                            if (total > FALLBACK_IMAGE_MAX_BYTES) {
                                logError(
                                    "EmbeddedComicDataSource",
                                    "下载图片超过上限 comicId=$comicId index=$imageIndex",
                                )
                                return@withContext null
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                    out.toByteArray()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(
                    "EmbeddedComicDataSource",
                    "下载图片异常 comicId=$comicId index=$imageIndex: ${e.message} URL=$imageUrl",
                )
                null
            }
        }
    }

    private suspend fun manageFavoriteFolder(
        type: FavoriteFolderType,
        folderId: String,
        name: String,
        operation: String,
        comicId: String = "",
    ): NetWorkResult<Unit> = safeEmbeddedCall<Unit>("内置 API $operation") {
        val result = requireNotNull(authenticatedEmbeddedClient.withClient { client ->
            client.manageFavoriteFolder(type, folderId, name, comicId)
        })
        check(result.isOk) { result.msg().orEmpty().ifBlank { operation } }
    }

    private fun ComicSearchOrderFilter.toEmbeddedOrderBy(): OrderBy = when (this) {
        ComicSearchOrderFilter.NEWEST -> OrderBy.LATEST
        ComicSearchOrderFilter.MOST_VIEWED -> OrderBy.MOST_VIEWED
        ComicSearchOrderFilter.MOST_PIC_COUNT -> OrderBy.MOST_IMAGES
        ComicSearchOrderFilter.MOST_LIKE_COUNT -> OrderBy.MOST_LIKED
    }

    private fun getEmbeddedClient() = embeddedClientManager.getClient()

    private suspend fun <T> withEmbeddedClient(
        block: suspend (io.github.jukomu.jmcomic.core.client.impl.JmApiClient) -> T,
    ): T =
        block(getEmbeddedClient())

    private fun fixImageUrl(url: String): String = fixEmbeddedImageUrl(url)

    private fun buildImageRequest(url: String): Request = Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", DeviceWebViewUserAgent.currentOrChromeFallback())
        .build()
}

/** Loads photo images first and falls back to the reader endpoint when photo data is unavailable. */
internal suspend fun loadEmbeddedImagesWithFallback(
    photo: suspend () -> List<JmImage>,
    read: suspend () -> List<JmImage>,
): List<JmImage> {
    val photoImages = try {
        photo()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }
    return photoImages.takeIf { it.isNotEmpty() } ?: read()
}

/**
 * 端到端受控预算的章节页表选路：
 * - 已知存在会话首选备用节点时，先给其短先行窗口，超时后再并发拉主线，避免 8 秒串行阻塞；
 * - 常规情况下先跑主线，超过 [primaryHedgeDelayMs] 仍未返回则并行启动备用 `/comic_read`，先到先赢并取消另一路。
 */
internal suspend fun <T : Any> resolveComicPicListWithBudget(
    hasPreferredAlternate: Boolean,
    totalBudgetMs: Long,
    preferredHeadstartMs: Long,
    primaryHedgeDelayMs: Long,
    clockMillis: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    fetchAlternate: suspend (maxHosts: Int, budgetMs: Long) -> T?,
    fetchPrimary: suspend (budgetMs: Long) -> T?,
): T? = coroutineScope {
    val deadlineMs = clockMillis() + totalBudgetMs.coerceAtLeast(1L)
    fun remainingMs(): Long = (deadlineMs - clockMillis()).coerceAtLeast(0L)

    suspend fun raceFirstNonNull(first: Deferred<T?>, second: Deferred<T?>): T? {
        val selected = select<Pair<T?, Deferred<T?>>> {
            first.onAwait { it to second }
            second.onAwait { it to first }
        }
        selected.first?.let { winner ->
            selected.second.cancel()
            return winner
        }
        return selected.second.await()
    }

    if (hasPreferredAlternate) {
        val preferredAlt = async { fetchAlternate(1, remainingMs()) }
        val earlyPreferred = withTimeoutOrNull(preferredHeadstartMs.coerceAtLeast(1L)) {
            preferredAlt.await()
        }
        if (earlyPreferred != null) return@coroutineScope earlyPreferred

        val remAfterHeadstart = remainingMs()
        if (remAfterHeadstart <= 0L) {
            preferredAlt.cancel()
            return@coroutineScope null
        }
        val primary = async { fetchPrimary(remAfterHeadstart) }
        val raced = if (preferredAlt.isCompleted) {
            primary.await()
        } else {
            raceFirstNonNull(preferredAlt, primary)
        }
        if (raced != null) return@coroutineScope raced

        val remForRest = remainingMs()
        return@coroutineScope if (remForRest > 0L) {
            fetchAlternate(Int.MAX_VALUE, remForRest)
        } else {
            null
        }
    }

    val primary = async { fetchPrimary(remainingMs()) }
    if (primaryHedgeDelayMs > 0L) {
        val earlyPrimary = withTimeoutOrNull(primaryHedgeDelayMs) {
            primary.await()
        }
        if (earlyPrimary != null) return@coroutineScope earlyPrimary
    }
    val rem = remainingMs()
    if (rem <= 0L) {
        primary.cancel()
        return@coroutineScope null
    }
    if (primary.isCompleted) {
        return@coroutineScope fetchAlternate(Int.MAX_VALUE, rem)
    }
    val alternate = async { fetchAlternate(Int.MAX_VALUE, rem) }
    raceFirstNonNull(primary, alternate)
}

internal fun buildComicPicListResponse(
    id: Int,
    photoAlbumId: String?,
    photoScrambleId: String?,
    images: List<JmImage>,
): ComicPicListResponse {
    return ComicPicListResponse(
        list = images.map { fixEmbeddedImageUrl(it.getDownloadUrl()) },
        __aId = photoAlbumId?.toIntOrNull() ?: id,
        __scrambleId = photoScrambleId?.toIntOrNull()
            ?: images.firstOrNull()?.scrambleId()?.toIntOrNull()
            ?: 0,
        __speed = "0",
    )
}

internal fun fixEmbeddedImageUrl(url: String): String {
    val secondHttps = url.indexOf("https://", 8)
    return if (secondHttps > 0) url.substring(secondHttps) else url
}

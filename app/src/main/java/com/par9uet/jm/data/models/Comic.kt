package com.par9uet.jm.data.models

data class Comic(
    val id: Int,
    val name: String,
    val authorList: List<String> = listOf(),
    val description: String,
    // 阅读次数
    val readCount: Int,
    val likeCount: Int,
    val commentCount: Int,
    val tagList: List<String>,
    // 相关角色
    val roleList: List<String>,
    // 相关作品
    val workList: List<String>,
    // 是否收藏
    val isCollect: Boolean = false,
    // 相关漫画
    val relateComicList: List<Comic> = listOf(),
    // 话数
    val comicChapterList: List<ComicChapter> = listOf(),
    val seriesId: String = "",
    // 价格
    val price: Int,
    // 是否购买
    val isBuy: Boolean = false,
    /** 上架时间原文（上游 addtime）；仅详情有值。 */
    val addTime: String = "",
) {
    /** A chapter and its series share one cover, including off-screen warming. */
    val coverComicId: Int get() = seriesId.toIntOrNull()?.takeIf { it > 0 } ?: id

    companion object {
        fun create(
            id: Int,
            name: String,
            authorList: List<String>,
            description: String = "",
            tagList: List<String> = emptyList(),
        ): Comic {
            return Comic(
                id = id,
                name = name,
                authorList = authorList,
                description = description,
                readCount = 0,
                likeCount = 0,
                commentCount = 0,
                tagList = tagList,
                roleList = listOf(),
                workList = listOf(),
                isCollect = false,
                relateComicList = listOf(),
                comicChapterList = listOf(),
                seriesId = "",
                price = 0,
                isBuy = false,
            )
        }
    }
}

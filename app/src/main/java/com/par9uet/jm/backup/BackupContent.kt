package com.par9uet.jm.backup

// 备份保护方式
const val BACKUP_PROTECTION_NONE = "none"
const val BACKUP_PROTECTION_PASSWORD = "password"
const val BACKUP_PROTECTION_PATTERN = "pattern"
const val BACKUP_PROTECTION_BOTH = "both"

/**
 * 用户选择要备份的内容类型。
 */
data class BackupContentOptions(
    val includeLocalSetting: Boolean = true,
    val includeComicCache: Boolean = false,
) {
    val isEmpty: Boolean get() = !includeLocalSetting && !includeComicCache
}

/**
 * 缓存目录备份：单个章节的信息。
 * 不包含图片文件，只保留章节 ID（即漫画 ID）和排序信息。
 */
data class ChapterBackup(
    val id: Int,
    val name: String,
    val sortOrder: Long,
)

/**
 * 缓存目录备份：一个漫画组的信息。
 * 多章节漫画会包含多个 ChapterBackup；单篇漫画 chapters 列表只有一个元素（id 与 groupId 相同）。
 */
data class ComicGroupBackup(
    val id: Int,
    val name: String,
    val authors: List<String>,
    val tags: List<String>,
    val chapters: List<ChapterBackup>,
) {
    val chapterCount: Int get() = chapters.size
}

/**
 * 缓存目录备份整体结构。
 */
data class ComicCacheBackup(
    val groups: List<ComicGroupBackup> = emptyList(),
)

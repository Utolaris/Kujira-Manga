package com.par9uet.jm.cache

import android.content.Context
import com.par9uet.jm.database.model.DownloadComic
import com.par9uet.jm.utils.tryCreateDir
import java.io.File

private const val COVER_FILE_NAME = "cover.webp"
internal val COMIC_IMAGE_EXTENSIONS = setOf("webp", "jpg", "jpeg", "png")
internal fun isComicImageExtension(extension: String): Boolean = extension.lowercase() in COMIC_IMAGE_EXTENSIONS

data class DownloadComicCacheConfig(
    val id: Int,
    val title: String,
    val authors: List<String>,
    val tags: List<String>,
    val cachePath: String,
    val coverPath: String,
    val chapters: List<DownloadComicCacheChapter>,
)

data class DownloadComicCacheChapter(
    val id: Int,
    val name: String,
    val path: String,
    val status: String,
    val imageCount: Int,
)

fun getComicDownloadRootDir(context: Context, comic: DownloadComic): File {
    return tryCreateDir(File(getDownloadDir(context), getComicCacheRootName(comic)))
}

// Titles are display metadata, not file identity. Existing downloads retain their saved zipPath.
fun getComicCacheRootName(comic: DownloadComic): String = "JM${comic.groupId.takeIf { it != 0 } ?: comic.id}"

fun getComicChapterDownloadDir(context: Context, comic: DownloadComic): File {
    return tryCreateDir(File(getComicDownloadRootDir(context, comic), getChapterCacheName(comic)))
}

fun getComicCoverDownloadFile(context: Context, comic: DownloadComic): File {
    return File(getComicDownloadRootDir(context, comic), COVER_FILE_NAME)
}

fun getChapterCacheName(comic: DownloadComic): String {
    return "chapter-${comic.id}"
}

fun listComicImageFiles(dir: File): List<File> {
    return dir.listFiles()
        ?.filter { it.isFile && isComicImageExtension(it.extension) }
        ?.sortedWith(compareBy<File> { it.nameWithoutExtension.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it.name })
        .orEmpty()
}


fun buildComicCacheConfig(
    comic: DownloadComic,
    chapters: List<DownloadComic>,
    rootPath: String,
    coverPath: String,
    imageFiles: (String) -> List<String>,
): DownloadComicCacheConfig = DownloadComicCacheConfig(
    id = comic.groupId.takeIf { it != 0 } ?: comic.id,
    title = comic.groupName.ifBlank { comic.name },
    authors = comic.authorList,
    tags = comic.tagList,
    cachePath = rootPath,
    coverPath = coverPath,
    chapters = chapters.sortedBy { it.createTime }.map { chapter ->
        DownloadComicCacheChapter(
            id = chapter.id,
            name = chapter.chapterName.ifBlank { if (chapters.size > 1) chapter.name else "单篇" },
            path = chapter.zipPath,
            status = chapter.status.persistedValue,
            imageCount = imageFiles(chapter.zipPath).size,
        )
    },
)

fun safeCacheFileName(name: String): String {
    val cleaned = name
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .trimEnd('.')
    return cleaned.ifBlank { "未命名漫画" }
}

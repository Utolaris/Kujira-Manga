package com.par9uet.jm.download.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.par9uet.jm.cache.cachePathLength
import com.par9uet.jm.cache.cachePathSize
import com.par9uet.jm.cache.isDocumentCachePath
import com.par9uet.jm.database.model.DownloadComic
import com.par9uet.jm.database.model.DownloadStatus
import com.par9uet.jm.download.model.DownloadItem
import com.par9uet.jm.download.model.DownloadItemStatus
import com.par9uet.jm.download.model.PdfExportMode
import com.par9uet.jm.reader.atom.DeviceLocalChapterFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class DownloadCacheSummary(val imageCount: Int, val totalBytes: Long)

interface DownloadExportOperations {
    suspend fun inspect(chapters: List<DownloadItem>, cachePath: String): DownloadCacheSummary
    suspend fun export(chapters: List<DownloadItem>, uri: String, mode: PdfExportMode)
}

/** Android document permission and PDF/file access stay behind this adapter. */
class DeviceDownloadExportOperations(private val context: Context) : DownloadExportOperations {
    override suspend fun inspect(chapters: List<DownloadItem>, cachePath: String): DownloadCacheSummary =
        withContext(Dispatchers.IO) {
            val infos = chapters.map { getCachedComicInfo(context, it.toRoomEntity()) }
            val rootBytes = cachePath.takeIf { it.isNotBlank() }?.let { cachePathSize(context, it) }
            DownloadCacheSummary(
                imageCount = infos.sumOf { it.imageCount },
                totalBytes = rootBytes
                    ?: infos.sumOf { it.totalBytes },
            )
        }

    override suspend fun export(chapters: List<DownloadItem>, uri: String, mode: PdfExportMode) {
        withContext(Dispatchers.IO) {
            require(chapters.isNotEmpty()) { "未选择可导出的缓存章节" }
            val entities = chapters.map { it.toRoomEntity() }
            val tree = uri.toUri()
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            when (mode) {
                PdfExportMode.Merge -> if (entities.size > 1) exportComicsToMergedPdf(context, entities, tree)
                    else exportComicToPdf(context, entities.single(), tree)
                PdfExportMode.SplitByChapter -> exportComicsToSeparatePdf(context, entities, tree)
            }
        }
    }
}

data class CachedComicInfo(
    val imageCount: Int,
    val totalBytes: Long,
    val imageDir: File?,
    val zipFile: File?
)

fun getCachedComicInfo(context: Context, comic: DownloadComic): CachedComicInfo {
    val imageDir = comic.zipPath.takeUnless(::isDocumentCachePath)?.let(::File)?.takeIf(File::isDirectory)
    val imageFiles = DeviceLocalChapterFiles(context).images(comic.id, comic)
    val zipFile = comic.zipPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile && it.exists() }
    val totalBytes = imageFiles.sumOf { cachePathLength(context, it) } + (zipFile?.length() ?: 0L)
    return CachedComicInfo(
        imageCount = imageFiles.size,
        totalBytes = totalBytes,
        imageDir = imageDir,
        zipFile = zipFile
    )
}

fun exportComicToPdf(
    context: Context,
    comic: DownloadComic,
    treeUri: Uri
): String {
    val imageFiles = DeviceLocalChapterFiles(context).images(comic.id, comic)
    if (imageFiles.isEmpty()) {
        throw IllegalStateException("未找到可导出的缓存图片")
    }

    val fileName = "${comic.name}_${comic.id}.pdf"
    return writeImagesToPdf(context, treeUri, fileName, imageFiles)
}

fun exportComicsToMergedPdf(
    context: Context,
    comics: List<DownloadComic>,
    treeUri: Uri
): String {
    val files = DeviceLocalChapterFiles(context)
    val imageFiles = comics.flatMap { files.images(it.id, it) }
    if (imageFiles.isEmpty()) {
        throw IllegalStateException("未找到可导出的缓存图片")
    }
    val groupName = comics.firstOrNull { it.groupName.isNotBlank() }?.groupName
        ?: comics.firstOrNull()?.name
        ?: "comic"
    val fileName = "${groupName}_合并_${comics.size}章.pdf"
    return writeImagesToPdf(context, treeUri, fileName, imageFiles)
}

fun exportComicsToSeparatePdf(
    context: Context,
    comics: List<DownloadComic>,
    treeUri: Uri
): List<String> {
    if (comics.isEmpty()) {
        throw IllegalStateException("没有可导出的缓存章节")
    }
    return comics.map { exportComicToPdf(context, it, treeUri) }
}

/** Export keeps its own Room adapter; download/molecule does not re-export entity mapping. */
private fun DownloadItem.toRoomEntity(): DownloadComic = DownloadComic(
    id = id,
    name = name,
    authorList = authorList,
    tagList = tagList,
    coverPath = coverPath,
    zipPath = zipPath,
    progress = progress,
    status = status.toRoomStatus(),
    createTime = createTime,
    groupId = groupId,
    groupName = groupName,
    chapterName = chapterName,
)

private fun DownloadItemStatus.toRoomStatus(): DownloadStatus = when (this) {
    DownloadItemStatus.PENDING -> DownloadStatus.PENDING
    DownloadItemStatus.DOWNLOADING -> DownloadStatus.DOWNLOADING
    DownloadItemStatus.PAUSED -> DownloadStatus.PAUSED
    DownloadItemStatus.COMPLETE -> DownloadStatus.COMPLETE
    DownloadItemStatus.ERROR -> DownloadStatus.ERROR
}

package com.par9uet.jm.download.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import com.par9uet.jm.cache.openCacheInputStream

private const val PDF_MAX_BITMAP_DIMENSION = 2000

internal fun writeImagesToPdf(
    context: Context,
    treeUri: Uri,
    fileName: String,
    imageFiles: List<String>
): String {
    val parentDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocumentId)
    val outputUri = DocumentsContract.createDocument(
        context.contentResolver,
        parentUri,
        "application/pdf",
        safeFileName(fileName)
    ) ?: throw IllegalStateException("无法创建 PDF 文件")

    var success = false
    try {
        val failedPages = mutableListOf<Int>()
        val output = context.contentResolver.openOutputStream(outputUri)
            ?: throw IllegalStateException("无法写入 PDF 文件，已尝试清理未完成文件")
        output.use { stream ->
            val document = PdfDocument()
            var pageIndex = 0
            try {
                imageFiles.forEachIndexed { index, file ->
                    var bitmap: Bitmap? = null
                    try {
                        bitmap = decodeBitmapForPdf(context, file)
                            ?: run {
                                failedPages.add(index + 1)
                                return@forEachIndexed
                            }
                        val pageWidth = bitmap.width.coerceAtLeast(1)
                        val pageHeight = bitmap.height.coerceAtLeast(1)
                        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageIndex + 1).create()
                        val page = document.startPage(pageInfo)
                        page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                        document.finishPage(page)
                        pageIndex++
                        bitmap.recycle()
                        bitmap = null
                    } catch (e: OutOfMemoryError) {
                        System.gc()
                        bitmap?.recycle()
                        failedPages.add(index + 1)
                    } catch (e: Exception) {
                        bitmap?.recycle()
                        failedPages.add(index + 1)
                    }
                }
                document.writeTo(stream)
            } finally {
                document.close()
            }
        }
        if (failedPages.isNotEmpty()) {
            throw IllegalStateException(
                "导出失败：${failedPages.size}/${imageFiles.size} 页无法写入（页码 ${failedPages.joinToString()}），已尝试清理未完成文件"
            )
        }
        success = true
        return outputUri.toString()
    } finally {
        if (!success) {
            // ContentResolver.delete is unreliable on DocumentsProvider trees; use the
            // same API as deleteCachePath so the incomplete SAF document is actually removed.
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, outputUri) }
        }
    }
}

private fun decodeBitmapForPdf(context: Context, path: String): Bitmap? {
    val boundsOptions = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }
    openCacheInputStream(context, path)?.use { BitmapFactory.decodeStream(it, null, boundsOptions) }
    val width = boundsOptions.outWidth
    val height = boundsOptions.outHeight
    if (width <= 0 || height <= 0) return null

    val sampleSize = calculateSampleSize(width, height)
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return openCacheInputStream(context, path)?.use { BitmapFactory.decodeStream(it, null, options) }
}

internal fun calculateSampleSize(width: Int, height: Int): Int {
    var sampleSize = 1
    val maxDim = maxOf(width, height)
    while (maxDim.toLong() > PDF_MAX_BITMAP_DIMENSION.toLong() * sampleSize) {
        sampleSize *= 2
    }
    return sampleSize
}

private fun safeFileName(name: String): String {
    // SAF display names garble on some devices when control chars slip through.
    return name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
        .trim()
        .ifBlank { "comic.pdf" }
}

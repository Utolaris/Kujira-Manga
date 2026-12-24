package com.par9uet.jm.ui.models

import androidx.compose.runtime.staticCompositionLocalOf
import com.par9uet.jm.data.models.Comic

/**
 * 按 id 取漫画详情，由组合根提供一次。
 *
 * 长按 JM{id} 的详情诊断与剪贴板预览共用 MainContentCoordinator 的读取规则。
 */
fun interface ComicDetailLoader {
    suspend fun load(comicId: Int): Comic?
}

val LocalComicDetailLoader = staticCompositionLocalOf<ComicDetailLoader?> { null }

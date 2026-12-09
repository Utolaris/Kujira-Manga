package com.par9uet.jm.ui.screens

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import com.par9uet.jm.ui.components.MotionButton as Button
import androidx.compose.material3.Icon
import com.par9uet.jm.ui.components.MotionIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import com.par9uet.jm.ui.interaction.rememberFavoritePulse
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.glass.GlassSurface
import com.par9uet.jm.ui.glass.GlassSurfaceStyle

/** 平板分屏极窄时自动回退到单条通栏底栏，保证每个操作图标至少保持 48dp 触控热区。 */
internal val TabletSplitBottomBarMinWidth: Dp = 440.dp

internal fun useSplitTabletBottomBar(tabletEnabled: Boolean, viewportWidth: Dp): Boolean =
    tabletEnabled && viewportWidth >= TabletSplitBottomBarMinWidth

/**
 * 平板底栏始终锚定左右下角，旋转时使用新窗口的边缘，不沿旧横屏绝对坐标飞回。
 */
@Composable
internal fun ComicDetailTabletBottomBar(
    modifier: Modifier = Modifier,
    barHeight: Dp,
    comic: Comic,
    lastReadChapterId: Int?,
    collectEnabled: Boolean,
    onCollect: () -> Unit,
    onChooseFavoriteFolder: () -> Unit,
    onRelated: () -> Unit,
    onDownload: () -> Unit,
    onRead: (Int) -> Unit,
    onChapters: () -> Unit,
) {
    val hasChapters = comic.comicChapterList.isNotEmpty()
    val readTargetId = lastReadChapterId
        ?: comic.comicChapterList.firstOrNull()?.id
        ?: comic.id
    BoxWithConstraints(modifier = modifier) {
        val iconCellSize = minOf(48.dp, ((maxWidth - 40.dp) / 8).coerceAtLeast(0.dp))
        val groupWidth = iconCellSize * 4
        GlassSurface(
            surfaceId = "comic-detail-actions-read",
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp)
                .width(groupWidth)
                .height(barHeight),
            style = GlassSurfaceStyle(cornerRadius = 32.dp),
        ) {
            Button(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp),
                onClick = { onRead(readTargetId) },
                shape = CircleShape,
            ) {
                Text(if (lastReadChapterId != null) "继续阅读" else "阅读")
            }
        }
        GlassSurface(
            surfaceId = "comic-detail-actions",
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp)
                .width(groupWidth)
                .height(barHeight),
            style = GlassSurfaceStyle(cornerRadius = 32.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailIconAction(
                    icon = if (comic.isCollect) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    pulseOnClick = true,
                    contentDescription = if (comic.isCollect) "已收藏" else "收藏",
                    tint = if (comic.isCollect) MaterialTheme.colorScheme.tertiary else null,
                    size = iconCellSize,
                    enabled = collectEnabled,
                    onClick = onCollect,
                    onLongClick = onChooseFavoriteFolder,
                    onLongClickLabel = if (comic.isCollect) "移动到收藏夹" else "选择收藏夹",
                )
                DetailIconAction(
                    icon = Icons.Default.AutoAwesome,
                    contentDescription = "相关",
                    size = iconCellSize,
                    onClick = onRelated,
                )
                DetailIconAction(
                    icon = Icons.Default.Download,
                    contentDescription = "缓存",
                    size = iconCellSize,
                    onClick = onDownload,
                )
                DetailIconAction(
                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                    contentDescription = "章节",
                    enabled = hasChapters,
                    size = iconCellSize,
                    onClick = onChapters,
                )
            }
        }
    }
}
@Composable
internal fun ComicDetailBottomBar(
    modifier: Modifier = Modifier,
    comic: Comic,
    lastReadChapterId: Int?,
    collectEnabled: Boolean,
    onCollect: () -> Unit,
    onChooseFavoriteFolder: () -> Unit,
    onRelated: () -> Unit,
    onDownload: () -> Unit,
    onRead: (Int) -> Unit,
    onChapters: () -> Unit,
) {
    val hasChapters = comic.comicChapterList.isNotEmpty()
    val readTargetId = lastReadChapterId
        ?: comic.comicChapterList.firstOrNull()?.id
        ?: comic.id

    GlassSurface(
        surfaceId = "comic-detail-actions",
        modifier = modifier,
        style = GlassSurfaceStyle(cornerRadius = 32.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val iconCellSize = 48.dp
            val readButtonWidth = (
                maxWidth - 16.dp - iconCellSize * 4
            ).coerceAtLeast(100.dp)

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    modifier = Modifier
                        .width(readButtonWidth)
                        .height(48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    onClick = { onRead(readTargetId) },
                    shape = CircleShape,
                ) {
                    Text(if (lastReadChapterId != null) "\u7ee7\u7eed\u9605\u8bfb" else "\u9605\u8bfb")
                }

                DetailIconAction(
                    icon = if (comic.isCollect) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    pulseOnClick = true,
                    contentDescription = if (comic.isCollect) "\u5df2\u6536\u85cf" else "\u6536\u85cf",
                    tint = if (comic.isCollect) MaterialTheme.colorScheme.tertiary else null,
                    size = iconCellSize,
                    enabled = collectEnabled,
                    onClick = onCollect,
                    onLongClick = onChooseFavoriteFolder,
                    onLongClickLabel = if (comic.isCollect) "移动到收藏夹" else "选择收藏夹",
                )
                DetailIconAction(
                    icon = Icons.Default.AutoAwesome,
                    contentDescription = "\u76f8\u5173",
                    size = iconCellSize,
                    onClick = onRelated,
                )
                DetailIconAction(
                    icon = Icons.Default.Download,
                    contentDescription = "\u7f13\u5b58",
                    size = iconCellSize,
                    onClick = onDownload,
                )
                DetailIconAction(
                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                    contentDescription = "\u7ae0\u8282",
                    enabled = hasChapters,
                    size = iconCellSize,
                    onClick = onChapters,
                )
            }
        }
    }
}
@Composable
internal fun DetailIconAction(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    pulseOnClick: Boolean = false,
    tint: androidx.compose.ui.graphics.Color? = null,
    size: Dp,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val pulse = rememberFavoritePulse()
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        tint != null -> tint
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val click = {
        if (pulseOnClick) pulse.trigger()
        onClick()
    }
    val iconContent: @Composable () -> Unit = {
        Icon(
            modifier = Modifier.graphicsLayer { scaleX = pulse.scale; scaleY = pulse.scale },
            imageVector = icon,
            contentDescription = contentDescription,
            tint = contentColor,
        )
    }
    if (onLongClick == null) {
        IconButton(modifier = Modifier.size(size), enabled = enabled, onClick = click, content = iconContent)
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = click,
                    onLongClick = onLongClick,
                    onLongClickLabel = onLongClickLabel,
                ),
            contentAlignment = Alignment.Center,
        ) {
            iconContent()
        }
    }
}

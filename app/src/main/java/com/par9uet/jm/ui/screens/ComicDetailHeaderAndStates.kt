package com.par9uet.jm.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import com.par9uet.jm.ui.interaction.CoverEasing
import com.par9uet.jm.ui.interaction.DetailReflowMillis
import com.par9uet.jm.ui.interaction.motionEnabled
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material3.ButtonDefaults
import com.par9uet.jm.ui.components.MotionButton as Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.components.ComicCoverImage
import com.par9uet.jm.ui.components.comicMetricText
import com.par9uet.jm.ui.components.CoverBlurredBackground
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import com.par9uet.jm.ui.models.LocalTabletLayoutEnabled
import com.par9uet.jm.ui.interaction.detailEntryCover
import com.par9uet.jm.ui.interaction.detailEntryContent
import com.par9uet.jm.ui.viewModel.ComicTrackingState
import com.par9uet.jm.ui.components.shimmer

@Composable
internal fun ComicDetailSkeleton(id: Int, headerTopPadding: Dp, bottomReserved: Dp, twoColumns: Boolean) {
    val tabletEnabled = LocalTabletLayoutEnabled.current
    val scrollState = rememberScrollState()
    if (tabletEnabled) {
        Box(Modifier.fillMaxSize()) {
            CoverBlurredBackground(id, LocalRemoteImageHost.current, Modifier.fillMaxSize())
            ComicDetailAdaptiveLayout(
                twoColumns = twoColumns,
                headerTopPadding = headerTopPadding,
                bottomReserved = bottomReserved,
                scrollState = scrollState,
                cover = { Box(it.aspectRatio(.75f).detailEntryCover(ready = false).clip(MaterialTheme.shapes.small).shimmer()) },
                metadata = { Column(Modifier.detailEntryContent(horizontal = true), verticalArrangement = Arrangement.spacedBy(10.dp)) { SkeletonMetadataBars() } },
                body = { TagSkeletonRow(Modifier.detailEntryContent()) },
            )
        }
        return
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(ComicDetailSectionSpacing),
    ) {
        PhoneDetailBackdrop(
            background = { CoverBlurredBackground(id, LocalRemoteImageHost.current, Modifier.matchParentSize(), imageAspectRatio = .75f) },
            header = {
                Row(
                    modifier = Modifier.padding(top = headerTopPadding, start = 16.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(Modifier.width(180.dp).aspectRatio(.75f).detailEntryCover(ready = false)
                        .clip(MaterialTheme.shapes.small).shimmer())
                    Column(
                        modifier = Modifier.weight(1f).detailEntryContent(horizontal = true),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { SkeletonMetadataBars() }
                }
            },
            tags = { TagSkeletonRow(Modifier.padding(horizontal = ComicDetailHorizontalPadding).detailEntryContent()) },
        )
    }
}
/** The phone backdrop includes tags and ends before the independently scrolling comments. */
@Composable
internal fun PhoneDetailBackdrop(
    background: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
    header: @Composable () -> Unit,
    tags: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        background()
        Column(verticalArrangement = Arrangement.spacedBy(ComicDetailSectionSpacing)) {
            header()
            tags()
        }
    }
}
/** 标题/作者/统计条的近似占位，几何对齐 ComicTitleAndAuthors + CompactStatsRow。 */
@Composable
private fun SkeletonMetadataBars() {
    Box(
        modifier = Modifier
            .fillMaxWidth(0.9f)
            .height(26.dp)
            .clip(MaterialTheme.shapes.small)
            .shimmer()
    )
    Box(
        modifier = Modifier
            .fillMaxWidth(0.65f)
            .height(26.dp)
            .clip(MaterialTheme.shapes.small)
            .shimmer()
    )
    Box(
        modifier = Modifier
            .fillMaxWidth(0.55f)
            .height(14.dp)
            .clip(MaterialTheme.shapes.small)
            .shimmer()
    )
    Box(
        modifier = Modifier
            .fillMaxWidth(0.35f)
            .height(12.dp)
            .clip(MaterialTheme.shapes.small)
            .shimmer()
    )
}
@Composable
internal fun ComicDetailErrorPage(
    errorMessage: String?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Error,
                contentDescription = "加载失败",
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.error
            )
            Text(
                text = errorMessage ?: "加载失败，请稍后重试",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onRetry) {
                Text("重试")
            }
            TextButton(onClick = onBack) {
                Text("返回")
            }
        }
    }
}
/** Keep the entry thumbnail until the real destination painter can draw without a fade. */
@Composable
internal fun ComicDetailCover(comic: Comic, modifier: Modifier = Modifier) {
    var ready by remember(comic.id) { mutableStateOf(false) }
    ComicCoverImage(comic = comic, modifier = modifier.detailEntryCover(ready), onReady = { ready = it })
}
/** 标题 + 可点击作者，详情页紧凑 header 与平板元数据列共用。 */
@Composable
internal fun ComicTitleAndAuthors(
    comic: Comic,
    onTagSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
    titleMaxLines: Int = Int.MAX_VALUE,
    onTitleClick: (() -> Unit)? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 标题与作者的字体字号互换：标题 titleMedium, 作者 titleLarge 且用主题主色
        Text(
            text = comic.name,
            style = MaterialTheme.typography.titleMedium,
            lineHeight = 1.5.em,
            fontWeight = FontWeight.Bold,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = if (onTitleClick != null) {
                Modifier.clickable(onClick = onTitleClick)
            } else {
                Modifier
            },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val authors = comic.authorList.filter { it.isNotBlank() && !it.trim().equals("N/A", ignoreCase = true) }
            if (authors.isEmpty()) {
                Text("未知作者", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            authors.forEach {
                key(it) {
                    Text(
                        modifier = Modifier.clickable(onClick = { onTagSearch(it) }),
                        text = it,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
/** 喜欢/浏览计数：两行纵排、左对齐（浏览量换行与喜欢量对齐）。 */
@Composable
internal fun ComicCompactStatsRow(comic: Comic, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ComicStatLine(icon = Icons.Default.Favorite, label = "喜欢", value = comicMetricText(comic.readCount, comic.likeCount))
        ComicStatLine(icon = Icons.Default.RemoveRedEye, label = "浏览", value = comicMetricText(comic.readCount, comic.readCount))
    }
}
@Composable
private fun ComicStatLine(icon: ImageVector, label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
/** JM 编号标签：样式与评论区「xxxx 年 x 月 x 日更新」一致（titleMedium + Bold + onSurfaceVariant）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComicJmIdLabel(
    comicId: Int,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Text(
        text = "JM$comicId",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    )
}
@Composable
internal fun ComicMetadataContent(
    comic: Comic,
    compact: Boolean = false,
    onTagSearch: (String) -> Unit,
    onTitleClick: (() -> Unit)? = null,
    onCopyId: () -> Unit = {},
    onShowDetail: (() -> Unit)? = null,
    trackingState: ComicTrackingState = ComicTrackingState(),
    onSubscribe: () -> Unit = {},
) {
    Column(
        modifier = Modifier.animateContentSize(tween(if (motionEnabled()) DetailReflowMillis else 0, easing = CoverEasing))
            .detailEntryContent(horizontal = true),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ComicTitleAndAuthors(
            comic = comic,
            onTagSearch = onTagSearch,
            onTitleClick = onTitleClick,
            titleMaxLines = if (compact) 3 else Int.MAX_VALUE,
        )
        if (compact) ComicCompactStatsRow(comic) else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ComicInfoListItem(
                modifier = Modifier.weight(.5f),
                icon = Icons.Default.Favorite,
                label = "\u559c\u6b22",
                value = comicMetricText(comic.readCount, comic.likeCount)
            )
            ComicInfoListItem(
                modifier = Modifier.weight(.5f),
                icon = Icons.Default.RemoveRedEye,
                label = "\u6d4f\u89c8",
                value = comicMetricText(comic.readCount, comic.readCount)
            )
        }
        // JM 编号从封面角标移到这里；点击复制保留，长按打开详情弹窗（原封面角标长按行为）
        ComicJmIdLabel(
            comicId = comic.id,
            onClick = onCopyId,
            onLongClick = onShowDetail,
        )
        ComicSubscriptionButton(comic.id, trackingState, onSubscribe)
    }
}
@Composable
internal fun ComicSubscriptionButton(id: Int, state: ComicTrackingState, onClick: () -> Unit) {
    if (state.id != id || !state.eligible) return
    val duration = if (motionEnabled()) 180 else 0
    val text = when {
        state.error != null -> "重试"
        state.subscribed == true -> "已订阅"
        else -> "订阅"
    }
    // Reserve the capsule's height while the initial status is unknown, so metadata stays still.
    // An idle unknown state also covers logged-out users, who still need the login entry.
    Box(Modifier.heightIn(min = 30.dp)) {
        AnimatedVisibility(
            visible = state.subscribed != null || !state.busy,
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    onClick = onClick,
                    enabled = !state.busy,
                    shape = CircleShape,
                    modifier = Modifier.height(30.dp).defaultMinSize(minWidth = 1.dp),
                    colors = ButtonDefaults.buttonColors(
                        disabledContainerColor = MaterialTheme.colorScheme.primary,
                        disabledContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    AnimatedContent(
                        targetState = text,
                        transitionSpec = {
                            (fadeIn(tween(duration)) togetherWith fadeOut(tween(duration)))
                                .using(SizeTransform { _, _ -> tween(duration, easing = CoverEasing) })
                        },
                        contentAlignment = Alignment.Center,
                        label = "comic-subscription-label",
                    ) { label -> Text(label) }
                }
                state.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

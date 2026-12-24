package com.par9uet.jm.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.ui.components.ComicContentTag
import com.par9uet.jm.ui.components.ComicRoleTag
import com.par9uet.jm.ui.components.ComicWorkTag
import com.par9uet.jm.ui.interaction.motionEnabled
import com.par9uet.jm.ui.components.shimmer
import kotlin.math.roundToInt

/** 标签/角色/作品统一成一个芯片流，逐行动画用。 */
private enum class ComicChipKind { TAG, ROLE, WORK }
private data class ComicChipSpec(val label: String, val kind: ComicChipKind)
/** M3 AssistChip 固定高度与芯片流间距。 */
private val TagChipHeight = 32.dp
private val TagChipSpacing = 5.dp
private const val TagInitialVisibleRows = 1
/** 行入场：透明度走贝塞尔缓动，缩放带轻微 overshoot（贝塞尔曲线 + 弹出感）。 */
private val TagRowEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private fun overshoot(t: Float, tension: Float = 1.5f): Float {
    if (t >= 1f) return 1f
    if (t <= 0f) return 0f
    val t1 = t - 1f
    return t1 * t1 * ((tension + 1f) * t1 + tension) + 1f
}
/**
 * 对外报告 [heightPx] 高度并裁剪绘制，但子内容仍按原始约束完整测量。
 * 用于「内容自身稳定测量行数、外层高度跑弹簧动画」的组合，避免尺寸反馈回路。
 */
private fun Modifier.fixedClipHeight(heightPx: Int): Modifier = clip(RectangleShape).layout { measurable, constraints ->
    val placeable = measurable.measure(
        Constraints(
            minWidth = 0,
            maxWidth = constraints.maxWidth,
            minHeight = 0,
            maxHeight = Constraints.Infinity,
        ),
    )
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width
    layout(width, heightPx) {
        placeable.place(0, 0)
    }
}
/** 加载中的单行标签形骨架占位，与数据到达后的初始高度一致。 */
@Composable
internal fun TagSkeletonRow(modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(TagChipSpacing)) {
        listOf(72, 110, 64).forEach { width ->
            Box(
                Modifier
                    .width(width.dp)
                    .height(TagChipHeight)
                    .clip(MaterialTheme.shapes.small)
                    .shimmer(),
            )
        }
    }
}
/**
 * 芯片流的逐行动画布局：
 * - 自定义 Layout 按宽度贪心装箱成行（M3 AssistChip 高度固定，行数即芯片分布）；
 * - [targetRows] 超过初始一行时，第 2 行起逐行弹出（每行 130ms 错峰，贝塞尔透明度 + overshoot 缩放）；
 * - 测量后报告真实行数与高度（内容测量恒为全高，无动画反馈回路）。
 */
@Composable
private fun AnimatedChipRows(
    chips: List<ComicChipSpec>,
    targetRows: Int,
    onRowsMeasured: (rows: Int, heightPx: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val revealed = remember(chips) { Animatable(TagInitialVisibleRows.toFloat()) }
    // 种子数据替换成完整标签时即使行数不变，也必须驱动新建的 Animatable。
    LaunchedEffect(chips, targetRows) {
        if (targetRows > TagInitialVisibleRows) {
            if (!motionEnabled()) {
                revealed.snapTo(targetRows.toFloat())
            } else {
                val duration = ((targetRows - TagInitialVisibleRows) * 45 + 140).coerceAtMost(280)
                revealed.animateTo(
                    targetRows.toFloat(),
                    tween(durationMillis = duration, easing = LinearEasing),
                )
            }
        }
    }
    Layout(
        modifier = modifier,
        content = {
            chips.forEach { spec ->
                when (spec.kind) {
                    ComicChipKind.TAG -> ComicContentTag(spec.label)
                    ComicChipKind.ROLE -> ComicRoleTag(spec.label)
                    ComicChipKind.WORK -> ComicWorkTag(spec.label)
                }
            }
        },
    ) { measurables, constraints ->
        val hPx = TagChipSpacing.roundToPx()
        val vPx = hPx
        val maxWidth = constraints.maxWidth
        var row = 0
        var x = 0
        val rowHeights = mutableListOf(0)
        val rowOf = IntArray(measurables.size)
        val xPos = IntArray(measurables.size)
        val placeables = measurables.map { it.measure(Constraints(maxWidth = maxWidth)) }
        placeables.forEachIndexed { index, placeable ->
            if (x > 0 && x + placeable.width > maxWidth) {
                row++
                x = 0
                rowHeights.add(0)
            }
            if (placeable.height > rowHeights[row]) rowHeights[row] = placeable.height
            rowOf[index] = row
            xPos[index] = x
            x += placeable.width + hPx
        }
        val fullHeight = (rowHeights.sum() + vPx * (rowHeights.size - 1)).coerceAtLeast(0)
        // AssistChip 的点击区域/字体缩放会影响真实行高，不能用固定 32dp 反推行数。
        onRowsMeasured(rowHeights.size, fullHeight)
        val revealedRows = revealed.value
        layout(maxWidth, fullHeight) {
            placeables.forEachIndexed { index, placeable ->
                val r = rowOf[index]
                val progress = (revealedRows - r).coerceIn(0f, 1f)
                if (progress > 0f) {
                    var y = 0
                    for (prev in 0 until r) {
                        y += rowHeights[prev] + vPx
                    }
                    placeable.placeWithLayer(xPos[index], y) {
                        alpha = TagRowEasing.transform(progress)
                        val scale = 0.72f + 0.28f * overshoot(progress)
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                }
            }
        }
    }
}
/** 标签/角色/作品芯片区：加载时单行骨架占位，数据到达后逐行弹出、高度弹簧过渡。 */
@Composable
internal fun ComicTagSection(
    comic: Comic,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
) {
    val chips = remember(comic.id, comic.tagList, comic.roleList, comic.workList) {
        buildList {
            comic.tagList.filter { it.isNotBlank() }.forEach { add(ComicChipSpec(it, ComicChipKind.TAG)) }
            comic.roleList.filter { it.isNotBlank() }.forEach { add(ComicChipSpec(it, ComicChipKind.ROLE)) }
            comic.workList.filter { it.isNotBlank() }.forEach { add(ComicChipSpec(it, ComicChipKind.WORK)) }
        }
    }
    var measuredRows by remember(comic.id) { mutableIntStateOf(0) }
    var measuredHeightPx by remember(comic.id) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val skeletonHeightPx = with(density) { TagChipHeight.roundToPx() }

    Box(modifier) {
        if (chips.isEmpty()) {
            if (isLoading) TagSkeletonRow()
            // 加载完成仍无标签：不再保留骨架或空白高度。
        } else {
            val heightAnim = remember(comic.id) { Animatable(skeletonHeightPx.toFloat()) }
            val targetHeightPx = measuredHeightPx
            LaunchedEffect(comic.id, targetHeightPx) {
                if (measuredRows > 0 && heightAnim.targetValue != targetHeightPx.toFloat()) {
                    if (!motionEnabled()) {
                        heightAnim.snapTo(targetHeightPx.toFloat())
                    } else {
                        heightAnim.animateTo(
                            targetHeightPx.toFloat(),
                            spring(dampingRatio = 1f, stiffness = 500f),
                        )
                    }
                }
            }
            Box(Modifier.fixedClipHeight(heightAnim.value.roundToInt())) {
                AnimatedChipRows(
                    chips = chips,
                    targetRows = measuredRows,
                    onRowsMeasured = { rows, height ->
                        measuredRows = rows
                        measuredHeightPx = height
                    },
                )
            }
        }
    }
}

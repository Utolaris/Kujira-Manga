package com.par9uet.jm.ui.screens.readScreen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.par9uet.jm.core.AppHaptics
import com.par9uet.jm.ui.interaction.motionEnabled
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/**
 * 多章节漫画触顶下拉进入上一章 / 触底上拉进入下一章的物理与阈值计算。
 */
internal object ReaderNextChapterPullDefaults {
    /** 需要用力拉动触发切章的原始拖动阈值（dp）。 */
    val TriggerRawPullDp = 180.dp
    /** 顶部/底部提示区域最大拉出高度（dp）。 */
    val MaxRevealHeightDp = 156.dp
}

/** 归一化拉动进度 `[0f, 1f]`，达到 `1f` 即超过阈值切章。 */
internal fun computeNextChapterPullProgress(
    rawPullPx: Float,
    thresholdPx: Float,
): Float {
    if (thresholdPx <= 0f || rawPullPx <= 0f) return 0f
    return (rawPullPx / thresholdPx).coerceIn(0f, 1f)
}

/** 非线性橡胶阻尼高度：起手跟手露出提示区域，越接近阈值阻力越明显。 */
internal fun computeNextChapterRevealedPx(
    rawPullPx: Float,
    maxRevealPx: Float,
): Float {
    if (maxRevealPx <= 0f || rawPullPx <= 0f) return 0f
    val normalized = rawPullPx / (maxRevealPx * 1.35f)
    return (maxRevealPx * (1.0 - exp(-normalized.toDouble()))).toFloat().coerceIn(0f, maxRevealPx)
}

internal fun shouldTriggerNextChapter(
    rawPullPx: Float,
    thresholdPx: Float,
    alreadyTriggered: Boolean,
): Boolean = !alreadyTriggered && thresholdPx > 0f && rawPullPx >= thresholdPx

/** 矮横屏或分屏窗口下按视口高度封顶触发阈值，避免需要划过半个屏幕才能切章。 */
internal fun effectiveNextChapterTriggerPx(
    defaultTriggerPx: Float,
    viewportHeightPx: Float,
): Float = if (viewportHeightPx > 0f) {
    minOf(defaultTriggerPx, viewportHeightPx * 0.24f).coerceAtLeast(1f)
} else {
    defaultTriggerPx
}

/** 矮横屏或分屏窗口下按视口高度封顶提示区最大展开高度。 */
internal fun effectiveNextChapterMaxRevealPx(
    defaultMaxRevealPx: Float,
    viewportHeightPx: Float,
): Float = if (viewportHeightPx > 0f) {
    minOf(defaultMaxRevealPx, viewportHeightPx * 0.22f).coerceAtLeast(1f)
} else {
    defaultMaxRevealPx
}

internal data class ReaderContainerColors(
    val background: Color,
    val content: Color,
    val secondaryContent: Color,
)

internal fun readerContainerColors(isDarkTheme: Boolean): ReaderContainerColors =
    if (isDarkTheme) {
        ReaderContainerColors(
            background = Color.Black,
            content = Color.White,
            secondaryContent = Color.White.copy(alpha = 0.62f),
        )
    } else {
        ReaderContainerColors(
            background = Color.White,
            content = Color.Black,
            secondaryContent = Color.Black.copy(alpha = 0.62f),
        )
    }

@Composable
internal fun rememberReaderContainerColors(): ReaderContainerColors {
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return remember(isDarkTheme) { readerContainerColors(isDarkTheme) }
}

/**
 * 多章节阅读器双向边界拉动切章容器：
 * - 浅色模式白底黑字，深色模式黑底白字，跟随应用当前主题模式；
 * - 触底继续用力上拉：内容上移并露出下方提示区域“进入下一章节”，超过阈值震动并自下而上切入下一章；
 * - 触顶继续用力下拉：内容下移并露出上方提示区域“进入上一章节”，超过阈值震动并自上而下切入上一章；
 * - 未达阈值松手则弹性收回。
 */
@Composable
internal fun ReaderNextChapterPullContainer(
    canPullPrevious: Boolean = false,
    previousChapterTitle: String? = null,
    onEnterPreviousChapter: (() -> Unit)? = null,
    canPullNext: Boolean = false,
    nextChapterTitle: String? = null,
    onEnterNextChapter: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    allowDirectVerticalPull: Boolean = false,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val animateMotion = motionEnabled()
    var viewportHeightPx by remember { mutableFloatStateOf(0f) }
    val defaultThresholdPx = with(density) { ReaderNextChapterPullDefaults.TriggerRawPullDp.toPx() }
    val defaultMaxRevealPx = with(density) { ReaderNextChapterPullDefaults.MaxRevealHeightDp.toPx() }
    val thresholdPx = effectiveNextChapterTriggerPx(defaultThresholdPx, viewportHeightPx)
    val maxRevealPx = effectiveNextChapterMaxRevealPx(defaultMaxRevealPx, viewportHeightPx)

    val currentCanPullPrev = rememberUpdatedState(canPullPrevious && onEnterPreviousChapter != null)
    val currentCanPullNext = rememberUpdatedState(canPullNext && onEnterNextChapter != null)
    val currentOnEnterPrev = rememberUpdatedState(onEnterPreviousChapter)
    val currentOnEnterNext = rememberUpdatedState(onEnterNextChapter)

    // 有符号原始拉动量：> 0 表示底部上拉（下一章），< 0 表示顶部下拉（上一章）。
    var signedRawPullPx by remember { mutableFloatStateOf(0f) }
    var triggered by remember { mutableStateOf(false) }
    // 有符号内容位移：< 0 向上移动露出底部区，> 0 向下移动露出顶部区。
    val revealedOffsetPx = remember { Animatable(0f) }

    LaunchedEffect(canPullPrevious, canPullNext) {
        if (!triggered) {
            val shouldClearBottom = signedRawPullPx > 0f && !canPullNext
            val shouldClearTop = signedRawPullPx < 0f && !canPullPrevious
            if (shouldClearBottom || shouldClearTop) {
                signedRawPullPx = 0f
                revealedOffsetPx.snapTo(0f)
            }
        }
    }

    fun syncRevealOffset(raw: Float) {
        val targetOffset = when {
            raw > 0f -> -computeNextChapterRevealedPx(raw, maxRevealPx)
            raw < 0f -> computeNextChapterRevealedPx(-raw, maxRevealPx)
            else -> 0f
        }
        scope.launch { revealedOffsetPx.snapTo(targetOffset) }
    }

    fun triggerChapter(enterPrevious: Boolean) {
        if (triggered) return
        triggered = true
        AppHaptics.success()
        if (enterPrevious) {
            currentOnEnterPrev.value?.invoke()
        } else {
            currentOnEnterNext.value?.invoke()
        }
    }

    fun settleBackIfNeeded() {
        if (triggered) return
        if (signedRawPullPx == 0f && revealedOffsetPx.value == 0f) return
        signedRawPullPx = 0f
        scope.launch {
            if (animateMotion) {
                revealedOffsetPx.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
            } else {
                revealedOffsetPx.snapTo(0f)
            }
        }
    }

    val nestedScrollConnection = remember(thresholdPx, maxRevealPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (triggered || source != NestedScrollSource.UserInput) return Offset.Zero
                // 已经拉出底部提示区域时，向下回滑优先收回拉出量。
                if (signedRawPullPx > 0f && available.y > 0f) {
                    val consumedY = minOf(signedRawPullPx, available.y)
                    signedRawPullPx = (signedRawPullPx - consumedY).coerceAtLeast(0f)
                    syncRevealOffset(signedRawPullPx)
                    return Offset(0f, consumedY)
                }
                // 已经拉出顶部提示区域时，向上回滑优先收回拉出量。
                if (signedRawPullPx < 0f && available.y < 0f) {
                    val retract = minOf(-signedRawPullPx, -available.y)
                    signedRawPullPx = (signedRawPullPx + retract).coerceAtMost(0f)
                    syncRevealOffset(signedRawPullPx)
                    return Offset(0f, -retract)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (triggered || source != NestedScrollSource.UserInput) return Offset.Zero
                // 触底继续上拉 -> 进入下一章节
                if (available.y < 0f && signedRawPullPx >= 0f && currentCanPullNext.value) {
                    signedRawPullPx += -available.y
                    syncRevealOffset(signedRawPullPx)
                    if (shouldTriggerNextChapter(signedRawPullPx, thresholdPx, triggered)) {
                        triggerChapter(enterPrevious = false)
                    }
                    return Offset(0f, available.y)
                }
                // 触顶继续下拉 -> 进入上一章节
                if (available.y > 0f && signedRawPullPx <= 0f && currentCanPullPrev.value) {
                    signedRawPullPx -= available.y
                    syncRevealOffset(signedRawPullPx)
                    if (shouldTriggerNextChapter(-signedRawPullPx, thresholdPx, triggered)) {
                        triggerChapter(enterPrevious = true)
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                settleBackIfNeeded()
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                settleBackIfNeeded()
                return Velocity.Zero
            }
        }
    }

    val pullProgress = computeNextChapterPullProgress(abs(signedRawPullPx), thresholdPx)
    val activeOffsetPx = revealedOffsetPx.value

    val directPullModifier = if (allowDirectVerticalPull) {
        Modifier.pointerInput(thresholdPx, maxRevealPx) {
            detectVerticalDragGestures(
                onDragEnd = { settleBackIfNeeded() },
                onDragCancel = { settleBackIfNeeded() },
                onVerticalDrag = { _, dragAmount ->
                    if (triggered) return@detectVerticalDragGestures
                    when {
                        // 正在拉出底部区时的反向收回
                        signedRawPullPx > 0f && dragAmount > 0f -> {
                            signedRawPullPx = (signedRawPullPx - dragAmount).coerceAtLeast(0f)
                            syncRevealOffset(signedRawPullPx)
                        }
                        // 正在拉出顶部区时的反向收回
                        signedRawPullPx < 0f && dragAmount < 0f -> {
                            signedRawPullPx = (signedRawPullPx - dragAmount).coerceAtMost(0f)
                            syncRevealOffset(signedRawPullPx)
                        }
                        // 末页向上拉 -> 下一章
                        dragAmount < 0f && currentCanPullNext.value -> {
                            signedRawPullPx += -dragAmount
                            syncRevealOffset(signedRawPullPx)
                            if (shouldTriggerNextChapter(signedRawPullPx, thresholdPx, triggered)) {
                                triggerChapter(enterPrevious = false)
                            }
                        }
                        // 首页向下拉 -> 上一章
                        dragAmount > 0f && currentCanPullPrev.value -> {
                            signedRawPullPx -= dragAmount
                            syncRevealOffset(signedRawPullPx)
                            if (shouldTriggerNextChapter(-signedRawPullPx, thresholdPx, triggered)) {
                                triggerChapter(enterPrevious = true)
                            }
                        }
                    }
                },
            )
        }
    } else {
        Modifier
    }

    val containerColors = rememberReaderContainerColors()
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportHeightPx = it.height.toFloat() }
            .background(containerColors.background)
            .nestedScroll(nestedScrollConnection)
            .then(directPullModifier),
    ) {
        // 漫画内容层：拉动时平滑位移，触发后保持当前位置并由 NavHost 纵向转场承接离场。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = activeOffsetPx
                },
        ) {
            content()
        }

        // 顶部提示区域（下拉进入上一章节）
        if (activeOffsetPx > 1f) {
            val revealedHeightDp = with(density) { activeOffsetPx.toDp() }
            ChapterPullRevealBanner(
                label = "进入上一章节",
                chapterTitle = previousChapterTitle,
                icon = Icons.Rounded.KeyboardArrowDown,
                pullProgress = pullProgress,
                colors = containerColors,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(revealedHeightDp),
            )
        }

        // 底部提示区域（上拉进入下一章节）
        if (activeOffsetPx < -1f) {
            val revealedHeightDp = with(density) { (-activeOffsetPx).toDp() }
            ChapterPullRevealBanner(
                label = "进入下一章节",
                chapterTitle = nextChapterTitle,
                icon = Icons.Rounded.KeyboardArrowUp,
                pullProgress = pullProgress,
                colors = containerColors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(revealedHeightDp),
            )
        }
    }
}

@Composable
private fun ChapterPullRevealBanner(
    label: String,
    chapterTitle: String?,
    icon: ImageVector,
    pullProgress: Float,
    colors: ReaderContainerColors,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        val labelAlpha = (pullProgress * 1.4f).coerceIn(0f, 1f)
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .graphicsLayer {
                    alpha = labelAlpha
                    val scale = 0.92f + 0.08f * pullProgress
                    scaleX = scale
                    scaleY = scale
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.content,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = label,
                    color = colors.content,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (!chapterTitle.isNullOrBlank()) {
                Text(
                    text = chapterTitle,
                    color = colors.secondaryContent,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

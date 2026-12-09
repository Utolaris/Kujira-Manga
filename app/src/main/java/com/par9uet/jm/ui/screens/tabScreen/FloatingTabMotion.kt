package com.par9uet.jm.ui.screens.tabScreen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 悬浮底栏胶囊的拖拽、速度拉伸与面板微跟手参数。
 * 设计参考 Hyper-PiliPlus / Deadliner `FloatingTabMotion.kt`。
 */
internal object FloatingTabMotionDefaults {
    const val MaximumStretch = 0.18f
    const val FullStretchTabsPerSecond = 8f
    const val MaximumPanelOffsetDp = 4f
}

internal fun floatingTabPanelDragFraction(
    dragOffsetPx: Float,
    panelWidthPx: Float,
): Float {
    if (panelWidthPx <= 0f) return 0f
    return (dragOffsetPx / panelWidthPx).coerceIn(-1f, 1f)
}

internal fun resolveFloatingTabTarget(
    position: Float,
    tabCount: Int,
): Int {
    if (tabCount <= 0) return 0
    return position.roundToInt().coerceIn(0, tabCount - 1)
}

internal fun floatingTabStretch(
    velocityPxPerSecond: Float,
    tabWidthPx: Float,
): Float {
    if (tabWidthPx <= 0f) return 0f
    val tabsPerSecond = abs(velocityPxPerSecond) / tabWidthPx
    return (
        tabsPerSecond /
            FloatingTabMotionDefaults.FullStretchTabsPerSecond *
            FloatingTabMotionDefaults.MaximumStretch
        ).coerceIn(0f, FloatingTabMotionDefaults.MaximumStretch)
}

internal fun floatingTabTransformOriginX(
    velocityPxPerSecond: Float,
    stretch: Float,
): Float {
    if (stretch <= 0f || velocityPxPerSecond == 0f) return 0.5f
    val direction = if (velocityPxPerSecond > 0f) 1f else -1f
    val normalizedStretch = (stretch / FloatingTabMotionDefaults.MaximumStretch).coerceIn(0f, 1f)
    return (0.5f + direction * normalizedStretch * 0.35f).coerceIn(0.15f, 0.85f)
}

@Stable
internal class FloatingTabMotionState(
    initialIndex: Int,
) {
    val settledPosition = Animatable(initialIndex.toFloat(), visibilityThreshold = 0.001f)
    var dragPosition: Float? by mutableStateOf(null)
        private set
    var isDragging by mutableStateOf(false)
        private set
    var isSettling by mutableStateOf(false)
        private set
    var velocityPxPerSecond by mutableFloatStateOf(0f)
        private set

    /**
     * 胶囊当前绘制位置：
     * - 拖拽中跟随手指 [dragPosition]；
     * - 松手回弹期间继续沿 [settledPosition] 的弹簧轨迹平滑落位，避免清掉 [dragPosition] 后跳回 Pager 位置；
     * - 静止后交回外部 [externalPosition]（如 Pager 滑动进度）。
     */
    fun resolvedPosition(externalPosition: Float): Float = when {
        dragPosition != null -> dragPosition!!
        isSettling -> settledPosition.value
        else -> externalPosition
    }

    fun startDrag(currentPosition: Float) {
        isSettling = false
        dragPosition = currentPosition
        isDragging = true
    }

    fun dragTo(
        positionInTabs: Float,
        tabCount: Int,
        velocityPxPerSecond: Float,
    ) {
        if (tabCount <= 0) return
        dragPosition = positionInTabs.coerceIn(0f, (tabCount - 1).toFloat())
        this.velocityPxPerSecond = velocityPxPerSecond
    }

    suspend fun finishDragTo(targetIndex: Int) {
        val from = dragPosition ?: settledPosition.value
        isDragging = false
        velocityPxPerSecond = 0f
        settledPosition.snapTo(from)
        isSettling = true
        dragPosition = null
        try {
            settledPosition.animateTo(
                targetValue = targetIndex.toFloat(),
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        } finally {
            isSettling = false
        }
    }

    fun cancelDrag() {
        isDragging = false
        isSettling = false
        velocityPxPerSecond = 0f
        dragPosition = null
    }
}

package com.par9uet.jm.ui.screens.tabScreen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.par9uet.jm.R
import com.par9uet.jm.core.performTickHaptic
import com.par9uet.jm.ui.glass.GlassSurface
import com.par9uet.jm.ui.glass.GlassSurfaceStyle
import com.par9uet.jm.ui.glass.GlassStyle
import com.par9uet.jm.ui.interaction.motionEnabled
import com.par9uet.jm.ui.navigation.MainTab
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

@Composable
fun BottomNavigationBarComponent(
    selectedTab: MainTab,
    onTabSelected: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
    navigationBarInset: Dp = 0.dp,
    indicatorPosition: () -> Float = { selectedTab.index.toFloat() },
) {
    PrimaryGlassBottomBar(
        selectedTab = selectedTab,
        onTabSelected = onTabSelected,
        modifier = modifier,
        navigationBarInset = navigationBarInset,
        indicatorPosition = indicatorPosition,
    )
}

@Composable
fun PrimaryGlassBottomBar(
    selectedTab: MainTab,
    onTabSelected: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
    style: GlassStyle = GlassStyle.Default,
    navigationBarInset: Dp = 0.dp,
    indicatorPosition: () -> Float = { selectedTab.index.toFloat() },
) {
    val tabCount = MainTab.ordered.size
    val maxTabIndex = MainTab.ordered.lastIndex.toFloat()
    val motion = remember { FloatingTabMotionState(selectedTab.index) }
    val panelReturnOffset = remember { Animatable(0f) }
    var directPanelDragOffset by remember { mutableStateOf<Float?>(null) }
    val motionScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val view = LocalView.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val currentIndicatorPosition = rememberUpdatedState(indicatorPosition)
    val currentOnTabSelected = rememberUpdatedState(onTabSelected)
    val animateMotion = motionEnabled()

    // The bottom bar must only own the region it needs. A full-screen modifier here would
    // create an invisible hit-test layer above page content and modal dialogs, blocking taps.
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(style.barHeight + style.outerMargin + navigationBarInset)
            .wrapContentHeight(Alignment.Bottom),
    ) {
        val barWidth = minOf(
            (maxWidth - style.outerMargin * 2).coerceAtLeast(0.dp),
            style.maxBarWidth,
        )
        val barWidthPx = with(density) { barWidth.toPx() }
        val itemWidth = barWidth / tabCount
        val itemWidthPx = with(density) { itemWidth.toPx() }
        val panelDragFraction = floatingTabPanelDragFraction(
            dragOffsetPx = directPanelDragOffset ?: panelReturnOffset.value,
            panelWidthPx = barWidthPx,
        )
        val panelOffsetPx = if (animateMotion) {
            with(density) { FloatingTabMotionDefaults.MaximumPanelOffsetDp.dp.toPx() } *
                sign(panelDragFraction) *
                EaseOut.transform(abs(panelDragFraction))
        } else {
            0f
        }
        val stretch by animateFloatAsState(
            targetValue = if (animateMotion) {
                floatingTabStretch(
                    velocityPxPerSecond = motion.velocityPxPerSecond,
                    tabWidthPx = itemWidthPx,
                )
            } else {
                0f
            },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh,
            ),
            label = "floating_tab_indicator_velocity_stretch",
        )
        val transformOriginX = floatingTabTransformOriginX(
            velocityPxPerSecond = motion.velocityPxPerSecond,
            stretch = stretch,
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = navigationBarInset + style.outerMargin),
        ) {
            GlassSurface(
                surfaceId = "primary-bottom-navigation",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset { IntOffset(panelOffsetPx.roundToInt(), 0) }
                    .width(barWidth)
                    .height(style.barHeight),
                style = GlassSurfaceStyle(
                    cornerRadius = style.cornerRadius,
                    material = style.material,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .offset {
                            val activePos = motion.resolvedPosition(currentIndicatorPosition.value())
                            val pos = activePos.coerceIn(0f, maxTabIndex)
                            IntOffset(x = (itemWidth * pos).roundToPx(), y = 0)
                        }
                        .width(itemWidth)
                        .fillMaxHeight()
                        .padding(4.dp)
                        .graphicsLayer {
                            scaleX = 1f + stretch
                            scaleY = 1f
                            transformOrigin = TransformOrigin(transformOriginX, 0.5f)
                        }
                        .clip(RoundedCornerShape(style.cornerRadius))
                        .background(
                            MaterialTheme.colorScheme.primary,
                        ),
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(itemWidthPx, isLtr, tabCount) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val basePosition = motion.resolvedPosition(currentIndicatorPosition.value())
                                    .coerceIn(0f, maxTabIndex)
                                val indicatorStartPx = if (isLtr) {
                                    basePosition * itemWidthPx
                                } else {
                                    (tabCount - 1 - basePosition) * itemWidthPx
                                }
                                if (down.position.x !in indicatorStartPx..(indicatorStartPx + itemWidthPx)) {
                                    return@awaitEachGesture
                                }

                                val downX = down.position.x
                                val velocityTracker = VelocityTracker()
                                velocityTracker.addPosition(down.uptimeMillis, down.position)
                                var dragging = false
                                var cancelled = false
                                var handledRelease = false
                                var lastDetentIndex = resolveFloatingTabTarget(basePosition, tabCount)

                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null) {
                                            cancelled = true
                                            break
                                        }
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val totalDragPx = change.position.x - downX
                                        if (!dragging && abs(totalDragPx) > viewConfiguration.touchSlop) {
                                            dragging = true
                                            motion.startDrag(basePosition)
                                        }
                                        if (dragging) {
                                            change.consume()
                                            directPanelDragOffset = totalDragPx
                                            val physicalVelocity = velocityTracker.calculateVelocity().x
                                            val logicalDirection = if (isLtr) 1f else -1f
                                            val nextPos = basePosition +
                                                totalDragPx / itemWidthPx * logicalDirection
                                            motion.dragTo(
                                                positionInTabs = nextPos,
                                                tabCount = tabCount,
                                                velocityPxPerSecond = physicalVelocity,
                                            )
                                            val detentIndex = resolveFloatingTabTarget(nextPos, tabCount)
                                            if (detentIndex != lastDetentIndex) {
                                                lastDetentIndex = detentIndex
                                                view.performTickHaptic()
                                            }
                                        }
                                        if (!change.pressed) break
                                    }

                                    handledRelease = true
                                    if (dragging && !cancelled) {
                                        val targetIndex = resolveFloatingTabTarget(
                                            position = motion.dragPosition ?: basePosition,
                                            tabCount = tabCount,
                                        )
                                        motionScope.launch { motion.finishDragTo(targetIndex) }
                                        currentOnTabSelected.value(MainTab.fromIndex(targetIndex))
                                    } else if (dragging) {
                                        motion.cancelDrag()
                                    }

                                    val releasedPanelOffset = directPanelDragOffset
                                    if (releasedPanelOffset != null) {
                                        motionScope.launch {
                                            panelReturnOffset.snapTo(releasedPanelOffset)
                                            directPanelDragOffset = null
                                            panelReturnOffset.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                    visibilityThreshold = 0.5f,
                                                ),
                                            )
                                        }
                                    }
                                } finally {
                                    // pointerInput 重启（如分屏调宽）会直接取消手势协程；确保清理拖拽状态防止胶囊卡在半途。
                                    if (!handledRelease) {
                                        if (dragging) motion.cancelDrag()
                                        directPanelDragOffset = null
                                    }
                                }
                            }
                        },
                ) {
                    MainTab.ordered.forEach { tab ->
                        val isSelected = tab == selectedTab
                        val contentColor = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(style.cornerRadius))
                                .clickable(
                                    role = Role.Tab,
                                    onClick = {
                                        view.performTickHaptic()
                                        onTabSelected(tab)
                                    },
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = tab.navigationLabel
                                    selected = isSelected
                                    role = Role.Tab
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            AnimatedMainTabIcon(
                                tab = tab,
                                selected = isSelected,
                                tint = contentColor,
                                animate = animateMotion,
                            )
                            Text(
                                text = tab.navigationLabel,
                                color = contentColor,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 平板左侧悬浮导航按钮几何。 */
internal object TabletFloatingNavDefaults {
    val width = 72.dp
    val outerMargin = 12.dp
    val itemHeight = 64.dp

    /** 设置一级页横屏双侧留白；竖屏仅在显示悬浮导航时用于左侧避让。 */
    val settingsHorizontalInset: Dp = width + outerMargin + 12.dp
}

/**
 * 平板左侧悬浮玻璃导航：与手机底栏同一套高斯模糊表面，三入口垂直居中。
 * 必须画在 `GlassCaptureHost` 的 overlay 内，否则会退化成纯色。
 */
@Composable
fun TabletFloatingNavigationButtons(
    selectedTab: MainTab,
    onTabSelected: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val animateMotion = motionEnabled()
    val view = LocalView.current
    GlassSurface(
        surfaceId = "tablet-floating-navigation",
        modifier = modifier
            .width(TabletFloatingNavDefaults.width),
        style = GlassSurfaceStyle(cornerRadius = 28.dp),
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            MainTab.ordered.forEach { tab ->
                val isSelected = tab == selectedTab
                val contentColor = if (isSelected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(TabletFloatingNavDefaults.itemHeight)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .clickable(
                            role = Role.Tab,
                            onClick = {
                                view.performTickHaptic()
                                onTabSelected(tab)
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = tab.navigationLabel
                            selected = isSelected
                            role = Role.Tab
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AnimatedMainTabIcon(
                            tab = tab,
                            selected = isSelected,
                            tint = contentColor,
                            animate = animateMotion,
                        )
                        Text(
                            text = tab.navigationLabel,
                            color = contentColor,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedMainTabIcon(
    tab: MainTab,
    selected: Boolean,
    tint: Color,
    animate: Boolean,
) {
    if (!animate) {
        MainTabIcon(tab = tab, contentDescription = null, tint = tint)
        return
    }
    AnimatedContent(
        targetState = selected,
        transitionSpec = {
            (fadeIn() + scaleIn(initialScale = 0.88f))
                .togetherWith(fadeOut() + scaleOut(targetScale = 1.06f))
        },
        label = "floating_tab_icon",
    ) {
        MainTabIcon(
            tab = tab,
            contentDescription = null,
            tint = tint,
        )
    }
}

@Composable
private fun MainTabIcon(
    tab: MainTab,
    contentDescription: String? = tab.navigationLabel,
    tint: Color? = null,
) {
    val resolvedTint = tint ?: LocalContentColor.current
    when (tab) {
        MainTab.Home -> Icon(
            painter = painterResource(R.drawable.home_icon),
            contentDescription = contentDescription,
            tint = resolvedTint,
        )
        MainTab.Collect -> Icon(
            imageVector = Icons.Filled.Bookmark,
            contentDescription = contentDescription,
            tint = resolvedTint,
        )
        MainTab.Settings -> Icon(
            painter = painterResource(R.drawable.person_icon),
            contentDescription = contentDescription,
            tint = resolvedTint,
        )
    }
}

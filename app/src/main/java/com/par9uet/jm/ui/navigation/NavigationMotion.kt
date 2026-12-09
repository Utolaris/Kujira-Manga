package com.par9uet.jm.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

object NavigationMotion {
    const val HierarchicalSpringStiffness = 700f
    const val HierarchicalSpringDampingRatio = 1f
    const val BackgroundParallaxFraction = 0.35f
    const val MainTabAnimationDurationMillis = 220
    const val ReaderEnterSettleDelayMillis = 240L
    const val HorizontalTransitionArg = "horizontal"
    const val VerticalTransitionArg = "vertical"
    const val VerticalFromTopTransitionArg = "vertical_top"

    val HierarchicalSpring: FiniteAnimationSpec<IntOffset> = spring(
        stiffness = HierarchicalSpringStiffness,
        dampingRatio = HierarchicalSpringDampingRatio,
    )

    val MainTabAnimationSpec: FiniteAnimationSpec<Float> = tween(
        durationMillis = MainTabAnimationDurationMillis,
        easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
    )

    fun isVerticalFromBottomTransition(value: String?): Boolean = value == VerticalTransitionArg

    fun isVerticalFromTopTransition(value: String?): Boolean = value == VerticalFromTopTransitionArg

    fun isVerticalTransition(value: String?): Boolean =
        isVerticalFromBottomTransition(value) || isVerticalFromTopTransition(value)

    fun hierarchicalEnter(): EnterTransition = slideInHorizontally(
        animationSpec = HierarchicalSpring,
        initialOffsetX = { fullWidth -> fullWidth },
    )

    fun hierarchicalExit(): ExitTransition = slideOutHorizontally(
        animationSpec = HierarchicalSpring,
        targetOffsetX = { fullWidth ->
            -(fullWidth * BackgroundParallaxFraction).roundToInt()
        },
    )

    fun hierarchicalPopEnter(): EnterTransition = slideInHorizontally(
        animationSpec = HierarchicalSpring,
        initialOffsetX = { fullWidth ->
            -(fullWidth * BackgroundParallaxFraction).roundToInt()
        },
    )

    fun hierarchicalPopExit(): ExitTransition = slideOutHorizontally(
        animationSpec = HierarchicalSpring,
        targetOffsetX = { fullWidth -> fullWidth },
    )

    fun verticalChapterEnter(): EnterTransition = slideInVertically(
        animationSpec = HierarchicalSpring,
        initialOffsetY = { fullHeight -> fullHeight },
    )

    fun verticalChapterExit(): ExitTransition = slideOutVertically(
        animationSpec = HierarchicalSpring,
        targetOffsetY = { fullHeight ->
            -(fullHeight * BackgroundParallaxFraction).roundToInt()
        },
    )

    fun verticalChapterFromTopEnter(): EnterTransition = slideInVertically(
        animationSpec = HierarchicalSpring,
        initialOffsetY = { fullHeight -> -fullHeight },
    )

    fun verticalChapterFromTopExit(): ExitTransition = slideOutVertically(
        animationSpec = HierarchicalSpring,
        targetOffsetY = { fullHeight ->
            (fullHeight * BackgroundParallaxFraction).roundToInt()
        },
    )
}

package com.par9uet.jm.ui.glass

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 三层低密度柔光玻璃阴影参数：
 * - ambient：大半径极低透明度环境漫反射
 * - outer：中半径主体浮空投影
 * - edge：极薄接触边，避免底栏与浅色背景糊成一片
 *
 * 设计参考 Hyper-PiliPlus / Deadliner `SoftGlassShadow.kt`（BalancedDiffuse 生产基线）。
 */
internal data class SoftGlassShadowTokens(
    val ambientRadius: Dp,
    val ambientAlpha: Float,
    val outerRadius: Dp,
    val outerAlpha: Float,
    val edgeRadius: Dp,
    val edgeAlpha: Float,
    val offsetY: Dp = 0.dp,
)

internal fun softGlassShadowTokens(isDark: Boolean): SoftGlassShadowTokens = if (isDark) {
    SoftGlassShadowTokens(
        ambientRadius = 22.dp,
        ambientAlpha = 0.045f,
        outerRadius = 11.dp,
        outerAlpha = 0.085f,
        edgeRadius = 4.dp,
        edgeAlpha = 0.030f,
        offsetY = 0.5.dp,
    )
} else {
    SoftGlassShadowTokens(
        ambientRadius = 26.dp,
        ambientAlpha = 0.035f,
        outerRadius = 10.dp,
        outerAlpha = 0.065f,
        edgeRadius = 2.dp,
        edgeAlpha = 0.014f,
        offsetY = 0.5.dp,
    )
}

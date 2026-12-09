package com.par9uet.jm.ui.glass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.annotation.RequiresApi
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import com.par9uet.jm.utils.log
import com.par9uet.jm.utils.logError
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class GlassSurfaceColors(
    val tint: Int,
    val topStroke: Int,
    val bottomStroke: Int,
)

/**
 * Draws one native glass surface from the shared source display list. The sharp foreground is
 * rendered by the sibling overlay ComposeView and is therefore never part of this view's source.
 */
@SuppressLint("ViewConstructor")
internal class GlassBackdropView(
    context: Context,
    private var style: GlassSurfaceStyle = GlassSurfaceStyle.Default,
    private val surfaceId: String = "glass-surface",
    private var backdropMode: GlassBackdropMode = GlassBackdropMode.Blur,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val surfaceRect = RectF()
    private val glassPath = Path()
    private val ambientShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frostedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bottomStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var colors = GlassSurfaceColors(
        tint = Color.TRANSPARENT,
        topStroke = Color.TRANSPARENT,
        bottomStroke = Color.TRANSPARENT,
    )
    private var source: GlassCaptureSource? = null
    private var sourceView: View? = null
    private var sourceRegionDirty = true
    private var geometryDirty = true
    private var nativeRenderState: NativeGlassRenderState? = createNativeRenderState(style)
    private var nativeFailureStreak = 0
    private var nativeRetryNotBeforeUptimeMs = 0L
    private var reportedDegraded = false
    /** 最近一次确认"共享底图有内容"的 gen；用于识别它在同一 gen 内被清空。 */
    private var contentSeenGeneration = -1

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        tintPaint.style = Paint.Style.FILL
        updatePaintMetrics()
    }

    fun setSurfaceStyle(newStyle: GlassSurfaceStyle) {
        if (style == newStyle) return
        style = newStyle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            nativeRenderState?.setMaterial(style.material, isDarkTint())
        }
        updatePaintMetrics()
        sourceRegionDirty = true
        geometryDirty = true
        invalidate()
    }

    fun setBackdropMode(mode: GlassBackdropMode) {
        if (backdropMode == mode) return
        backdropMode = mode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            nativeRenderState?.renderNode?.discardDisplayList()
        }
        nativeRenderState = createNativeRenderState(style)
        nativeFailureStreak = 0
        nativeRetryNotBeforeUptimeMs = 0L
        reportedDegraded = false
        sourceRegionDirty = true
        geometryDirty = true
        invalidate()
    }

    fun setSource(newSource: GlassCaptureSource, newSourceView: View) {
        source = newSource
        sourceView = newSourceView
        sourceRegionDirty = true
        invalidate()
    }

    fun markSurfacePositionChanged() {
        sourceRegionDirty = true
        invalidate()
    }

    fun setColors(newColors: GlassSurfaceColors) {
        if (colors == newColors) return
        colors = newColors
        if (Build.VERSION.SDK_INT >= 31) nativeRenderState?.setMaterial(style.material, isDarkTint())
        geometryDirty = true
        tintPaint.color = colors.tint
        topStrokePaint.color = colors.topStroke
        bottomStrokePaint.color = colors.bottomStroke
        val shadowBase = Color.argb(1, 0, 0, 0)
        ambientShadowPaint.color = shadowBase
        outerShadowPaint.color = shadowBase
        edgeShadowPaint.color = shadowBase
        updatePaintMetrics()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        geometryDirty = true
        sourceRegionDirty = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        updateGeometryIfNeeded()
        if (surfaceRect.isEmpty) return

        val radius = cornerRadiusPx()
        canvas.drawRoundRect(surfaceRect, radius, radius, ambientShadowPaint)
        canvas.drawRoundRect(surfaceRect, radius, radius, outerShadowPaint)
        canvas.drawRoundRect(surfaceRect, radius, radius, edgeShadowPaint)

        val sharedSource = source
        val canAttempt = canAttemptNativeRender()
        val sourceAvailable = sharedSource?.nativeCaptureAvailable == true
        val hardwareAccelerated = canvas.isHardwareAccelerated
        // 共享底图的显示列表可能在没有重录的情况下变为空（实测：gen 不变、dirty=false，
        // 而 sharedHasDisplayList 从 true 变 false）。此时录出来的区域是一片空气——
        // 画面上就是"面板有底色、没有高斯模糊"，而且不会有任何失败日志。
        //
        // 只在"同一个 gen 曾经有内容、现在变空"这种**跳变**上请求一次重录：
        // 不去门控本帧的录制/绘制（万一某些设备上该信号偏差就会把偶发降级做成永久降级），
        // 也不会逐帧抖动（请求一次即 gen 前进，之后就没人再问，静态源照样收敛）。
        val sourceHasContent = sharedSource?.sharedHasDisplayList() == true
        if (canAttempt && sharedSource != null && hardwareAccelerated) {
            val sourceGeneration = sharedSource.generation
            if (sourceHasContent) {
                contentSeenGeneration = sourceGeneration
            } else if (contentSeenGeneration == sourceGeneration) {
                contentSeenGeneration = -1
                sharedSource.markDirty()
            }
        }
        if (
            canAttempt &&
            sharedSource != null &&
            sharedSource.nativeCaptureAvailable &&
            hardwareAccelerated &&
            (sourceRegionDirty || (Build.VERSION.SDK_INT >= 31 && nativeRenderState?.renderNode?.hasDisplayList() != true))
        ) {
            recordSourceRegion(sharedSource)
        }

        if (
            canAttempt &&
            sharedSource != null &&
            sourceAvailable &&
            hardwareAccelerated &&
            !sourceRegionDirty && sourceHasContent
        ) {
            drawNativeBackdrop(canvas)
        }

        // On API 30 this translucent tint is the complete fallback. On API 31+ it is drawn over
        // the blurred source RenderNode, keeping the same material geometry on every device.
        canvas.drawRoundRect(
            surfaceRect,
            cornerRadiusPx(),
            cornerRadiusPx(),
            if (backdropMode == GlassBackdropMode.Frosted) frostedPaint else tintPaint,
        )
        drawDirectionalStroke(canvas, topStrokePaint, clipTop = true)
        drawDirectionalStroke(canvas, bottomStrokePaint, clipTop = false)
    }

    /** 原生模糊当前是否可尝试：退避窗口内直接跳过，避免每帧都撞同一个 GPU 失败。 */
    private fun canAttemptNativeRender(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            nativeRenderState != null &&
            SystemClock.uptimeMillis() >= nativeRetryNotBeforeUptimeMs

    private fun updateGeometryIfNeeded() {
        if (!geometryDirty) return

        surfaceRect.set(0f, 0f, width.toFloat(), height.toFloat())
        glassPath.rewind()
        glassPath.addRoundRect(
            surfaceRect,
            cornerRadiusPx(),
            cornerRadiusPx(),
            Path.Direction.CW,
        )
        if (backdropMode == GlassBackdropMode.Frosted && !surfaceRect.isEmpty) {
            // Dense enough for text over detailed manga, with a soft diagonal light falloff.
            // Only a small gradient is drawn; no source bitmap or RenderEffect is needed.
            val rgb = colors.tint and 0x00FFFFFF
            frostedPaint.shader = LinearGradient(
                0f, 0f, surfaceRect.width(), surfaceRect.height(),
                intArrayOf((0xF2 shl 24) or rgb, (0xDB shl 24) or rgb, (0xED shl 24) or rgb),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        geometryDirty = false
    }

    @RequiresApi(31)
    private fun recordSourceRegion(sharedSource: GlassCaptureSource) {
        val sourceView = sourceView ?: return
        if (sourceView.width <= 0 || sourceView.height <= 0) return

        val padding = style.material.blurRadiusPx()
        val captureLeftInSurface = -padding
        val captureTopInSurface = -padding
        val captureWidth = max(1, ceil((surfaceRect.width() + padding * 2f) * BackdropDownsampleScale).toInt())
        val captureHeight = max(1, ceil((surfaceRect.height() + padding * 2f) * BackdropDownsampleScale).toInt())

        val sourceLocation = IntArray(2)
        val surfaceLocation = IntArray(2)
        sourceView.getLocationInWindow(sourceLocation)
        getLocationInWindow(surfaceLocation)
        val captureLeftInSource =
            surfaceLocation[0] + captureLeftInSurface - sourceLocation[0]
        val captureTopInSource =
            surfaceLocation[1] + captureTopInSurface - sourceLocation[1]

        try {
            nativeRenderState?.record(
                width = captureWidth,
                height = captureHeight,
                sourceLeft = captureLeftInSource,
                sourceTop = captureTopInSource,
                sourceNode = sharedSource.renderNode,
                padding = padding * BackdropDownsampleScale,
                corner = cornerRadiusPx() * BackdropDownsampleScale,
                downsampleScale = BackdropDownsampleScale,
            )
            // The region references the shared RenderNode, so new source content is visible
            // automatically. Re-record this transform only when geometry/source/style changes.
            sourceRegionDirty = false
            if (nativeFailureStreak > 0) {
                nativeFailureStreak = 0
                if (reportedDegraded) {
                    reportedDegraded = false
                    log("GlassBackdropView", "[$surfaceId] 原生模糊恢复")
                }
            }
        } catch (_: RuntimeException) {
            // A transient GPU failure (heavy reader bitmaps under RenderEffect) must not degrade
            // this surface to translucent tint until it is destroyed — that is the "面板偶尔变
            // 成纯色、过一会儿又好了" symptom. Back off, rebuild the RenderNode and keep retrying;
            // a successful record (or a recreated view when the bar is shown again) clears it.
            nativeFailureStreak++
            val backoffMs = (RetryBackoffStepMs * nativeFailureStreak).coerceAtMost(RetryBackoffMaxMs)
            nativeRetryNotBeforeUptimeMs = SystemClock.uptimeMillis() + backoffMs
            nativeRenderState = createNativeRenderState(style)
            sourceRegionDirty = true
            if (!reportedDegraded) {
                reportedDegraded = true
                logError(
                    "GlassBackdropView",
                    "[$surfaceId] 原生模糊失败（第 ${nativeFailureStreak} 次）：${backoffMs}ms 后重试，" +
                        "退避窗口内退化为纯色（不再永久降级）",
                )
            }
        }
    }

    @RequiresApi(31)
    private fun drawNativeBackdrop(canvas: Canvas) {
        val nativeState = nativeRenderState ?: return
        val padding = style.material.blurRadiusPx()
        val upscale = 1f / BackdropDownsampleScale
        canvas.withSave {
            clipPath(glassPath)
            translate(-padding, -padding)
            scale(upscale, upscale)
            drawRenderNode(nativeState.renderNode)
        }
    }

    private fun drawDirectionalStroke(canvas: Canvas, paint: Paint, clipTop: Boolean) {
        val split = surfaceRect.top + surfaceRect.height() / 2f
        if (clipTop) {
            canvas.withClip(surfaceRect.left, surfaceRect.top, surfaceRect.right, split) {
                drawRoundRect(surfaceRect, cornerRadiusPx(), cornerRadiusPx(), paint)
            }
        } else {
            canvas.withClip(surfaceRect.left, split, surfaceRect.right, surfaceRect.bottom) {
                drawRoundRect(surfaceRect, cornerRadiusPx(), cornerRadiusPx(), paint)
            }
        }
    }

    private fun updatePaintMetrics() {
        val material = style.material
        val dark = isDarkTint()
        val strokeScale = if (material.effect == com.par9uet.jm.data.models.GlassEffect.Soft) {
            if (dark) 0.75f else 1.25f
        } else {
            1f
        }
        val strokeWidth = material.borderWidth.value * density * strokeScale
        topStrokePaint.strokeWidth = strokeWidth
        bottomStrokePaint.strokeWidth = strokeWidth

        val tokens = softGlassShadowTokens(dark)
        val offsetY = tokens.offsetY.value * density
        ambientShadowPaint.setShadowLayer(
            tokens.ambientRadius.value * density,
            0f,
            offsetY,
            Color.argb((tokens.ambientAlpha * 255f).toInt().coerceIn(0, 255), 0, 0, 0),
        )
        outerShadowPaint.setShadowLayer(
            tokens.outerRadius.value * density,
            0f,
            offsetY,
            Color.argb((tokens.outerAlpha * 255f).toInt().coerceIn(0, 255), 0, 0, 0),
        )
        edgeShadowPaint.setShadowLayer(
            tokens.edgeRadius.value * density,
            0f,
            offsetY,
            Color.argb((tokens.edgeAlpha * 255f).toInt().coerceIn(0, 255), 0, 0, 0),
        )
    }

    private fun cornerRadiusPx(): Float = min(
        style.cornerRadius.value * density,
        surfaceRect.height() / 2f,
    )

    private fun GlassMaterialStyle.blurRadiusPx(): Float = blurRadius.value * density

    private fun isDarkTint(): Boolean = androidx.core.graphics.ColorUtils.calculateLuminance(colors.tint) < 0.5

    @RequiresApi(31)
    private class NativeGlassRenderState(
        private var material: GlassMaterialStyle,
        private var dark: Boolean,
        private val density: Float,
    ) {
        val renderNode = android.graphics.RenderNode("JmGlassSurface")
        private var width = 0
        private var height = 0
        private var padding = 0f
        private var corner = 0f
        private var downsampleScale = BackdropDownsampleScale

        init { renderNode.setClipToBounds(true) }

        fun setMaterial(value: GlassMaterialStyle, isDark: Boolean) {
            if (material == value && dark == isDark) return
            material = value
            dark = isDark
            updateEffect()
        }

        private fun updateEffect() {
            renderNode.setRenderEffect(
                createGlassRenderEffect(
                    material = material,
                    dark = dark,
                    density = density * downsampleScale,
                    width = width.toFloat(),
                    height = height.toFloat(),
                    padding = padding,
                    cornerRadius = corner,
                ),
            )
        }

        fun record(
            width: Int,
            height: Int,
            sourceLeft: Float,
            sourceTop: Float,
            sourceNode: android.graphics.RenderNode,
            padding: Float,
            corner: Float,
            downsampleScale: Float,
        ) {
            if (
                this.width != width ||
                this.height != height ||
                this.padding != padding ||
                this.corner != corner ||
                this.downsampleScale != downsampleScale
            ) {
                this.width = width
                this.height = height
                this.padding = padding
                this.corner = corner
                this.downsampleScale = downsampleScale
                updateEffect()
            }
            renderNode.setPosition(0, 0, width, height)
            val recordingCanvas = renderNode.beginRecording(width, height)
            try {
                recordingCanvas.save()
                recordingCanvas.scale(downsampleScale, downsampleScale)
                recordingCanvas.translate(-sourceLeft, -sourceTop)
                recordingCanvas.drawRenderNode(sourceNode)
                recordingCanvas.restore()
            } finally { renderNode.endRecording() }
        }
    }

    private fun createNativeRenderState(style: GlassSurfaceStyle): NativeGlassRenderState? {
        return if (
            backdropMode == GlassBackdropMode.Blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        ) {
            NativeGlassRenderState(style.material, isDarkTint(), density)
        } else {
            null
        }
    }

    private companion object {
        /** 强模糊背景做 0.5x 线性下采样（像素量降为 1/4），显著减轻 GPU 填充率开销，前景文字保持原分辨率。 */
        const val BackdropDownsampleScale = 0.5f
        const val RetryBackoffStepMs = 250L
        const val RetryBackoffMaxMs = 2_000L
    }
}

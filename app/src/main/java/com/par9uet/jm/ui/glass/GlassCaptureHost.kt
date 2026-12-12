package com.par9uet.jm.ui.glass

import com.par9uet.jm.ui.theme.LocalGlassAppearance
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollFactory
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import com.par9uet.jm.ui.models.LocalTabletLayoutEnabled
import com.par9uet.jm.ui.models.DetailMotionControl
import com.par9uet.jm.ui.models.DetailEntryControl
import com.par9uet.jm.ui.models.LocalDetailMotion
import com.par9uet.jm.ui.models.LocalDetailEntry
import com.par9uet.jm.ui.models.CoverNavigator
import com.par9uet.jm.ui.models.CoverAnchorRegistry
import com.par9uet.jm.ui.models.LocalCoverNavigator
import com.par9uet.jm.ui.models.LocalCoverAnchors
import com.par9uet.jm.ui.models.LocalCoverPageKey
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.theme.ExtendedColorScheme
import com.par9uet.jm.ui.theme.ExtendedTheme
import com.par9uet.jm.ui.theme.LocalExtendedColors
import com.par9uet.jm.ui.models.ListPositionMemory
import com.par9uet.jm.ui.interaction.LocalListPositionMemory

import kotlin.math.roundToInt

/**
 * Hosts one source composition and one transparent foreground composition. Any number of
 * [GlassSurface] instances in the foreground share the source display list.
 */
@Composable
fun GlassCaptureHost(
    modifier: Modifier = Modifier,
    backdropMode: GlassBackdropMode = GlassBackdropMode.Blur,
    bottomEdgeMaskHeight: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp(0f),
    sourceContent: @Composable () -> Unit,
    overlayContent: @Composable () -> Unit,
) {
    val sourceContentState = rememberUpdatedState(sourceContent)
    val overlayContentState = rememberUpdatedState(overlayContent)
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val shapes = MaterialTheme.shapes
    val extendedColors = ExtendedTheme.colors
    val mainNavController = LocalMainNavController.current
    val minimumInteractiveComponentSize = LocalMinimumInteractiveComponentSize.current
    val tabletLayoutEnabled = LocalTabletLayoutEnabled.current
    val overscrollFactory = LocalOverscrollFactory.current
    val listPositionMemory = LocalListPositionMemory.current
    val detailMotion = LocalDetailMotion.current
    val detailEntry = LocalDetailEntry.current
    val coverNavigator = LocalCoverNavigator.current
    val coverAnchors = LocalCoverAnchors.current
    val coverPageKey = LocalCoverPageKey.current ?: (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
    val glassAppearance = LocalGlassAppearance.current
    val context = LocalContext.current
    val bottomEdgeMaskHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        bottomEdgeMaskHeight.toPx().coerceAtLeast(0f)
    }

    AndroidView(
        modifier = modifier,
        factory = {
            GlassCaptureHostView(context).apply {
                setBackdropMode(backdropMode)
                setBottomEdgeMaskHeightPx(bottomEdgeMaskHeightPx)
                setContents(
                    sourceContent = { sourceContentState.value() },
                    overlayContent = { overlayContentState.value() },
                )
                updateTheme(
                    colorScheme = colorScheme,
                    typography = typography,
                    shapes = shapes,
                    extendedColors = extendedColors,
                    mainNavController = mainNavController,
                    minimumInteractiveComponentSize = minimumInteractiveComponentSize,
                    tabletLayoutEnabled = tabletLayoutEnabled,
                    overscrollFactory = overscrollFactory,
                    listPositionMemory = listPositionMemory,
                    detailMotion = detailMotion,
                    detailEntry = detailEntry,
                    coverNavigator = coverNavigator,
                    coverAnchors = coverAnchors,
                    coverPageKey = coverPageKey,
                    glassAppearance = glassAppearance,
                )
            }
        },
        update = { host ->
            host.setBackdropMode(backdropMode)
            host.setBottomEdgeMaskHeightPx(bottomEdgeMaskHeightPx)
            host.updateTheme(
                colorScheme = colorScheme,
                typography = typography,
                shapes = shapes,
                extendedColors = extendedColors,
                mainNavController = mainNavController,
                minimumInteractiveComponentSize = minimumInteractiveComponentSize,
                tabletLayoutEnabled = tabletLayoutEnabled,
                overscrollFactory = overscrollFactory,
                listPositionMemory = listPositionMemory,
                detailMotion = detailMotion,
                detailEntry = detailEntry,
                coverNavigator = coverNavigator,
                coverAnchors = coverAnchors,
                coverPageKey = coverPageKey,
                glassAppearance = glassAppearance,
            )
        },
        onRelease = GlassCaptureHostView::dispose,
    )
}

internal class GlassCaptureHostView(context: Context) :
    FrameLayout(context),
    GlassSurfaceRegistry {

    private val fallbackPositionMemory = ListPositionMemory()

    private data class ThemeState(
        val colorScheme: ColorScheme,
        val typography: Typography,
        val shapes: Shapes,
        val extendedColors: ExtendedColorScheme,
        val mainNavController: NavHostController,
        val minimumInteractiveComponentSize: androidx.compose.ui.unit.Dp,
        val tabletLayoutEnabled: Boolean,
        val overscrollFactory: OverscrollFactory?,
        val listPositionMemory: ListPositionMemory,
        val detailMotion: DetailMotionControl?,
        val detailEntry: DetailEntryControl?,
        val coverNavigator: CoverNavigator?,
        val coverAnchors: CoverAnchorRegistry?,
        val coverPageKey: String?,
        val glassAppearance: com.par9uet.jm.data.models.GlassAppearance,
    )

    private data class RegisteredSurface(
        val style: GlassSurfaceStyle,
        val alpha: Float,
        val scale: Float = 1f,
        val bounds: GlassSurfaceBounds? = null,
    )

    private val sourceComposeView = GlassSourceComposeView(context)
    private val overlayComposeView = ComposeView(context)
    private val sourceContentState = mutableStateOf<(@Composable () -> Unit)?>(null)
    private val overlayContentState = mutableStateOf<(@Composable () -> Unit)?>(null)
    private val themeState = mutableStateOf<ThemeState?>(null)
    private val registeredSurfaces = linkedMapOf<String, RegisteredSurface>()
    private val backdropViews = linkedMapOf<String, GlassBackdropView>()
    private var currentColorScheme: ColorScheme? = null
    private var isDarkTheme = false
    private var surfaceSyncPosted = false
    private var isCapturingSource = false
    private var backdropMode = GlassBackdropMode.Blur
    private var bottomEdgeMaskHeightPx = 0f
    private val bottomEdgeMaskPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var bottomEdgeMaskShaderDirty = true
    private var dirtyWhileFrozen = false
    private val freezeRegistry = GlassBackdropFreezeLeaseRegistry { frozen ->
        if (!frozen && dirtyWhileFrozen) {
            dirtyWhileFrozen = false
            sourceCapture.markDirty()
            invalidate()
        }
    }
    private val sourceCapture = GlassCaptureSource(
        sourceView = sourceComposeView,
        onCaptureStart = { isCapturingSource = true },
        onCaptureEnd = { isCapturingSource = false },
    )

    @get:androidx.annotation.VisibleForTesting
    internal val sourceCaptureGeneration: Int get() = sourceCapture.generation

    init {
        setWillNotDraw(true)
        clipChildren = false

        sourceComposeView.layoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
        )
        overlayComposeView.layoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
        )
        sourceComposeView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnDetachedFromWindow,
        )
        overlayComposeView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnDetachedFromWindow,
        )
        overlayComposeView.isClickable = false
        overlayComposeView.isFocusable = false

        addView(sourceComposeView)
        addView(overlayComposeView)

        // The capture is refreshed only when the source composition reports a real change
        // (invalidation or layout request). Re-marking dirty from inside every draw would
        // make the host redraw forever and Compose instrumentation never reaches idle.
        sourceComposeView.onSourceInvalidated = {
            if (!isCapturingSource) {
                if (freezeRegistry.isFrozen && sourceCapture.sharedHasDisplayList()) {
                    dirtyWhileFrozen = true
                } else {
                    sourceCapture.markDirty()
                }
            }
        }

        sourceComposeView.contentCallback = {
            val theme = themeState.value
            val content = sourceContentState.value
            if (theme != null && content != null) {
                ThemedContent(theme) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                drawRect(theme.colorScheme.background)
                                drawContent()
                            },
                    ) {
                        content()
                    }
                }
            }
        }

        overlayComposeView.setContent {
            val theme = themeState.value
            val content = overlayContentState.value
            if (theme != null && content != null) {
                CompositionLocalProvider(
                    LocalGlassSurfaceRegistry provides this@GlassCaptureHostView,
                    LocalGlassBackdropFreeze provides freezeRegistry,
                ) {
                    ThemedContent(theme) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            content()
                        }
                    }
                }
            }
        }
    }

    fun setContents(
        sourceContent: @Composable () -> Unit,
        overlayContent: @Composable () -> Unit,
    ) {
        sourceContentState.value = sourceContent
        overlayContentState.value = overlayContent
        sourceCapture.markDirty()
        invalidate()
    }

    fun setBackdropMode(mode: GlassBackdropMode) {
        if (backdropMode == mode) return
        backdropMode = mode
        backdropViews.values.forEach { it.setBackdropMode(mode) }
        sourceCapture.markDirty()
        invalidate()
    }

    /** 底栏后方渐隐遮罩：独立画在源内容与玻璃层之间，不进入模糊采样源且不拦截触摸。 */
    fun setBottomEdgeMaskHeightPx(heightPx: Float) {
        val clamped = heightPx.coerceAtLeast(0f)
        if (bottomEdgeMaskHeightPx == clamped) return
        bottomEdgeMaskHeightPx = clamped
        bottomEdgeMaskShaderDirty = true
        invalidate()
    }

    fun updateTheme(
        colorScheme: ColorScheme,
        typography: Typography,
        shapes: Shapes,
        extendedColors: ExtendedColorScheme,
        mainNavController: NavHostController,
        minimumInteractiveComponentSize: androidx.compose.ui.unit.Dp,
        tabletLayoutEnabled: Boolean,
        overscrollFactory: OverscrollFactory? = null,
        listPositionMemory: ListPositionMemory = fallbackPositionMemory,
        detailMotion: DetailMotionControl? = null,
        detailEntry: DetailEntryControl? = null,
        coverNavigator: CoverNavigator? = null,
        coverAnchors: CoverAnchorRegistry? = null,
        coverPageKey: String? = null,
        glassAppearance: com.par9uet.jm.data.models.GlassAppearance = com.par9uet.jm.data.models.GlassAppearance(),
    ) {
        val newTheme = ThemeState(
            colorScheme = colorScheme,
            typography = typography,
            shapes = shapes,
            extendedColors = extendedColors,
            mainNavController = mainNavController,
            minimumInteractiveComponentSize = minimumInteractiveComponentSize,
            tabletLayoutEnabled = tabletLayoutEnabled,
            overscrollFactory = overscrollFactory,
            listPositionMemory = listPositionMemory,
            detailMotion = detailMotion,
            detailEntry = detailEntry,
            coverNavigator = coverNavigator,
            coverAnchors = coverAnchors,
            coverPageKey = coverPageKey,
            glassAppearance = glassAppearance,
        )
        val themeChanged = themeState.value != newTheme
        themeState.value = newTheme
        currentColorScheme = colorScheme
        isDarkTheme = colorScheme.background.luminance() < 0.5f
        setBackgroundColor(colorScheme.background.toArgb())
        if (themeChanged) {
            bottomEdgeMaskShaderDirty = true
            sourceCapture.markDirty()
            backdropViews.forEach { (surfaceId, view) ->
                val style = registeredSurfaces[surfaceId]?.style ?: GlassSurfaceStyle.Default
                view.setColors(colorsFor(style.material))
            }
            invalidate()
        }
    }

    override fun updateSurface(
        surfaceId: String,
        style: GlassSurfaceStyle,
        alpha: Float,
        scale: Float,
        bounds: GlassSurfaceBounds,
    ) {
        val next = RegisteredSurface(
            style = style,
            alpha = alpha.coerceIn(0f, 1f),
            scale = scale.coerceAtLeast(0.1f),
            bounds = bounds,
        )
        if (registeredSurfaces[surfaceId] == next) return
        val firstSurface = registeredSurfaces.isEmpty()
        registeredSurfaces[surfaceId] = next
        if (firstSurface) {
            // Capture is skipped while no surface is registered; the first glass panel must
            // force a fresh source record or it would sample an empty/stale display list.
            sourceCapture.markDirty()
        }
        backdropViews[surfaceId]?.let { applySurfaceVisuals(it, next) }
        scheduleSurfaceSync()
    }

    override fun updateSurfaceStyle(
        surfaceId: String,
        style: GlassSurfaceStyle,
        alpha: Float,
        scale: Float,
    ) {
        // 只更新已经注册过的面。**不要**在面还没注册时凭空插入一条注册：
        // GlassSurface 的 SideEffect（本方法）在 Compose 里先于 layout 的 onGloballyPositioned
        // （updateSurface）执行，插入的注册没有 bounds，会让紧随其后的 updateSurface 看到
        // registeredSurfaces 非空 ⇒ firstSurface=false ⇒ 跳过"第一个玻璃面必须强制重录"，
        // 于是面板重新出现时沿用一个已经失效/为空的共享底图（表现为只有底色、没有模糊）。
        // 未注册时直接忽略是安全的：onGloballyPositioned 带的 alpha/style/scale 都是当前值。
        val previous = registeredSurfaces[surfaceId] ?: return
        val next = RegisteredSurface(
            style = style,
            alpha = alpha.coerceIn(0f, 1f),
            scale = scale.coerceAtLeast(0.1f),
            bounds = previous.bounds,
        )
        if (previous == next) return
        registeredSurfaces[surfaceId] = next
        backdropViews[surfaceId]?.let { applySurfaceVisuals(it, next) }
    }

    private fun applySurfaceVisuals(view: GlassBackdropView, registration: RegisteredSurface) {
        view.alpha = registration.alpha
        view.scaleX = registration.scale
        view.scaleY = registration.scale
        view.pivotX = 0f
        view.pivotY = 0f
        view.setSurfaceStyle(registration.style)
        view.setColors(colorsFor(registration.style.material))
    }

    override fun removeSurface(surfaceId: String) {
        registeredSurfaces.remove(surfaceId)
        backdropViews.remove(surfaceId)?.let(::removeView)
        scheduleSurfaceSync()
    }

    fun dispose() {
        sourceCapture.release()
        sourceContentState.value = null
        overlayContentState.value = null
        registeredSurfaces.clear()
        backdropViews.values.forEach(::removeView)
        backdropViews.clear()
        sourceComposeView.disposeComposition()
        overlayComposeView.disposeComposition()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        bottomEdgeMaskShaderDirty = true
        sourceCapture.markDirty()
        backdropViews.values.forEach { it.markSurfacePositionChanged() }
        scheduleSurfaceSync()
        invalidate()
    }

    /** Records the source once, replays it for the screen, then draws glass and sharp foreground. */
    override fun dispatchDraw(canvas: Canvas) {
        val time = drawingTime
        var sourceDrawn = false
        if (
            backdropMode == GlassBackdropMode.Blur &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && registeredSurfaces.isNotEmpty() &&
            !(freezeRegistry.isFrozen && sourceCapture.sharedHasDisplayList())
        ) {
            // Idle hosts (no glass surfaces) and frozen hosts reuse the last valid backdrop.
            val generationBefore = sourceCapture.generation
            sourceDrawn = sourceCapture.draw(canvas) { recordingCanvas ->
                drawChild(recordingCanvas, sourceComposeView, time)
            }
            if (sourceCapture.generation != generationBefore) {
                // Backdrop views only notice a new source generation while drawing, so they
                // must be redrawn in this same frame to keep the glass in sync.
                backdropViews.values.forEach { view ->
                    if (view.visibility != View.GONE) {
                        view.invalidate()
                    }
                }
            }
        }
        if (!sourceDrawn) drawChild(canvas, sourceComposeView, time)
        drawBottomEdgeMask(canvas)
        backdropViews.values.forEach { view ->
            if (view.visibility != View.GONE) {
                drawChild(canvas, view, time)
            }
        }
        drawChild(canvas, overlayComposeView, time)
    }

    private fun drawBottomEdgeMask(canvas: Canvas) {
        val maskHeight = bottomEdgeMaskHeightPx
        if (maskHeight <= 0f || width <= 0 || height <= 0) return
        val top = (height - maskHeight).coerceAtLeast(0f)
        if (bottomEdgeMaskShaderDirty) {
            val base = currentColorScheme?.background ?: return
            val transparent = base.copy(alpha = 0f).toArgb()
            val mid = base.copy(alpha = 0.56f).toArgb()
            val solid = base.copy(alpha = 0.90f).toArgb()
            bottomEdgeMaskPaint.shader = android.graphics.LinearGradient(
                0f, top, 0f, height.toFloat(),
                intArrayOf(transparent, mid, solid),
                floatArrayOf(0f, 0.58f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            bottomEdgeMaskShaderDirty = false
        }
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), bottomEdgeMaskPaint)
    }

    private fun scheduleSurfaceSync() {
        if (surfaceSyncPosted) return
        surfaceSyncPosted = true
        postOnAnimation {
            surfaceSyncPosted = false
            syncSurfaceViews()
        }
    }

    private fun syncSurfaceViews() {
        // A surface can report an invalid/zero-size bound briefly while its Compose parent is
        // being remeasured. Keep the last native backdrop until GlassSurface explicitly removes
        // the surface; otherwise a later layout pass may not re-register an identical bound.
        val activeIds = registeredSurfaces.keys

        backdropViews.keys
            .filter { it !in activeIds }
            .toList()
            .forEach { surfaceId ->
                backdropViews.remove(surfaceId)?.let(::removeView)
            }

        val hostLocation = IntArray(2)
        getLocationInWindow(hostLocation)
        var layoutChanged = false
        registeredSurfaces.forEach { (surfaceId, registration) ->
            val bounds = registration.bounds ?: return@forEach
            if (bounds.width <= 0f || bounds.height <= 0f) return@forEach

            val view = backdropViews.getOrPut(surfaceId) {
                layoutChanged = true
                GlassBackdropView(context, registration.style, surfaceId, backdropMode).also {
                    it.setSource(sourceCapture, sourceComposeView)
                    it.setColors(colorsFor(registration.style.material))
                    addView(it, childCount - 1)
                }
            }
            view.setSurfaceStyle(registration.style)
            view.setColors(colorsFor(registration.style.material))
            view.alpha = registration.alpha
            view.scaleX = registration.scale
            view.scaleY = registration.scale
            view.pivotX = 0f
            view.pivotY = 0f

            val left = (bounds.left - hostLocation[0]).roundToInt()
            val top = (bounds.top - hostLocation[1]).roundToInt()
            val width = maxOf(1, bounds.width.roundToInt())
            val height = maxOf(1, bounds.height.roundToInt())
            val currentParams = view.layoutParams as? LayoutParams
            if (
                currentParams == null ||
                currentParams.leftMargin != left ||
                currentParams.topMargin != top ||
                currentParams.width != width ||
                currentParams.height != height
            ) {
                layoutChanged = true
                view.markSurfacePositionChanged()
                view.layoutParams = LayoutParams(width, height).apply {
                    leftMargin = left
                    topMargin = top
                }
            }
        }
        if (layoutChanged) {
            requestLayout()
        }
    }

    private fun colorsFor(material: GlassMaterialStyle): GlassSurfaceColors {
        val colorScheme = currentColorScheme ?: return GlassSurfaceColors(
            tint = 0,
            topStroke = 0,
            bottomStroke = 0,
        )
        return GlassSurfaceColors(
            tint = colorScheme.surfaceContainer.copy(alpha = if (material.effect == com.par9uet.jm.data.models.GlassEffect.Soft)
                softGlassProfile(material.softLevel, isDarkTheme).tintAlpha else material.tintAlpha).toArgb(),
            topStroke = if (material.effect == com.par9uet.jm.data.models.GlassEffect.Soft) {
                if (isDarkTheme) 0x28FFFFFF else 0x70FFFFFF
            } else if (isDarkTheme) 0x06FFFFFF else 0x11000000,
            bottomStroke = if (isDarkTheme) 0x11FFFFFF else 0x20000000,
        )
    }

    @Composable
    private fun ThemedContent(theme: ThemeState, content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalExtendedColors provides theme.extendedColors,
            LocalGlassAppearance provides theme.glassAppearance,
            LocalMainNavController provides theme.mainNavController,
            LocalMinimumInteractiveComponentSize provides theme.minimumInteractiveComponentSize,
            LocalTabletLayoutEnabled provides theme.tabletLayoutEnabled,
            LocalOverscrollFactory provides theme.overscrollFactory,
            LocalListPositionMemory provides theme.listPositionMemory,
            LocalDetailMotion provides theme.detailMotion,
            LocalDetailEntry provides theme.detailEntry,
            LocalCoverNavigator provides theme.coverNavigator,
            LocalCoverAnchors provides theme.coverAnchors,
            LocalCoverPageKey provides theme.coverPageKey,
        ) {
            MaterialTheme(
                colorScheme = theme.colorScheme,
                typography = theme.typography,
                shapes = theme.shapes,
                content = content,
            )
        }
    }
}

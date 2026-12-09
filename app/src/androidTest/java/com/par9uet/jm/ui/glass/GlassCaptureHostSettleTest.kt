package com.par9uet.jm.ui.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderNode
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.descendants
import androidx.navigation.compose.rememberNavController
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.theme.LocalExtendedColors
import com.par9uet.jm.ui.theme.extendedColorSchemeFor
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression test for the GlassCaptureHost feedback loop: any draw of the source used to
 * re-mark the capture dirty, so the host kept re-recording and redrawing forever and Compose
 * instrumentation on a real device never reached idle. A static source must settle, while a
 * real content change must still refresh the capture (no stale glass).
 */
class GlassCaptureHostSettleTest {
    @Test fun sourceDisplayListIsRecordedOnceAndReplayedUntilContentChanges() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 31)
        compose.runOnUiThread {
            val view = View(compose.activity).apply { layout(0, 0, 120, 120) }
            var recordings = 0
            val source = GlassCaptureSource(view, {}, {})
            val output = RenderNode("glass-test-output").apply { setPosition(0, 0, 120, 120) }
            fun frame() {
                val canvas = output.beginRecording()
                try {
                    assertTrue(source.draw(canvas) { recordings++; it.drawColor(Color.RED) })
                    // A glass region references the exact source node used by the screen.
                    canvas.drawRenderNode(source.renderNode)
                } finally { output.endRecording() }
            }
            try {
                frame(); frame()
                assertEquals(1, recordings)
                source.markDirty()
                frame()
                assertEquals(2, recordings)
                source.renderNode.discardDisplayList()
                frame()
                assertEquals("A lost display list must recover", 3, recordings)
                val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                try {
                    assertTrue("Software drawing must use the normal view path", !source.draw(Canvas(bitmap)) { error("hardware only") })
                } finally { bitmap.recycle() }
            } finally {
                source.renderNode.discardDisplayList()
                output.discardDisplayList()
            }
        }
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val sourceText = mutableStateOf("静态内容")
    private val drawCount = AtomicInteger(0)
    @Volatile private var observing = false
    private val backdropMode = mutableStateOf(GlassBackdropMode.Blur)

    @Test
    fun frostedSourceUpdatesWithoutCaptureAndCanSwitchBackToBlur() {
        backdropMode.value = GlassBackdropMode.Frosted
        startHost()
        compose.runOnIdle {
            assertEquals(0, captureHost().sourceCaptureGeneration)
            sourceText.value = "翻页后内容"
        }
        compose.runOnIdle {
            assertEquals("磨砂模式不应捕获漫画底图", 0, captureHost().sourceCaptureGeneration)
            backdropMode.value = GlassBackdropMode.Blur
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            compose.waitUntil(10_000) { captureHost().sourceCaptureGeneration > 0 }
        }
    }

    @Test
    fun frostedGradientDrawsWithoutSourceAndUpdatesWithTheme() {
        compose.runOnUiThread {
            val view = GlassBackdropView(compose.activity, backdropMode = GlassBackdropMode.Frosted)
            view.layout(0, 0, 300, 300)
            val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
            try {
                for (tint in listOf(Color.WHITE, Color.BLACK)) {
                    view.setColors(GlassSurfaceColors(tint, Color.TRANSPARENT, Color.TRANSPARENT))
                    bitmap.eraseColor(Color.TRANSPARENT)
                    view.draw(Canvas(bitmap))
                    val top = bitmap.getPixel(150, 50)
                    val middle = bitmap.getPixel(150, 150)
                    assertTrue("材质应保持半透明且能遮住漫画细节", Color.alpha(middle) in 215..245)
                    assertNotEquals("应绘制渐变而非纯色底板", Color.alpha(top), Color.alpha(middle))
                    assertEquals(tint and 0x00FFFFFF, middle and 0x00FFFFFF)
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun captureHost(): GlassCaptureHostView =
        compose.activity.findViewById<ViewGroup>(android.R.id.content)
            .descendants.filterIsInstance<GlassCaptureHostView>().first()

    @Test
    fun staticSourceStopsSchedulingDraws() {
        org.junit.Assume.assumeTrue("Native blur capture requires API 31", android.os.Build.VERSION.SDK_INT >= 31)
        startHost()
        waitForCapture()
        compose.waitForIdle()

        val listener = ViewTreeObserver.OnDrawListener {
            if (observing) drawCount.incrementAndGet()
        }
        val settled = CountDownLatch(1)
        val vsyncFrames = 45
        compose.runOnUiThread {
            compose.activity.window.decorView.viewTreeObserver.addOnDrawListener(listener)
            drawCount.set(0)
            observing = true
            var remaining = vsyncFrames
            val choreographer = Choreographer.getInstance()
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (--remaining <= 0) {
                        settled.countDown()
                    } else {
                        choreographer.postFrameCallback(this)
                    }
                }
            }
            choreographer.postFrameCallback(callback)
        }
        try {
            assertTrue("VSync observation timed out", settled.await(5, TimeUnit.SECONDS))
            val drift = drawCount.get()
            // A settled static screen draws ~0 frames; the old loop produced one per frame.
            assertTrue("静态 UI 在 $vsyncFrames 帧内仍重绘 $drift 次，捕获循环未收敛", drift <= 3)
        } finally {
            observing = false
            compose.runOnUiThread {
                compose.activity.window.decorView.viewTreeObserver.removeOnDrawListener(listener)
            }
        }
    }

    @Test
    fun sourceContentChangeStillRefreshesTheCapture() {
        org.junit.Assume.assumeTrue("Native blur capture requires API 31", android.os.Build.VERSION.SDK_INT >= 31)
        startHost()
        waitForCapture()
        val before = captureGeneration()
        compose.runOnIdle { sourceText.value = "内容已变化" }
        compose.waitUntil(10_000) { captureGeneration() > before }
        assertTrue("Source content must update the actual capture", captureGeneration() > before)
    }

    private fun captureGeneration(): Int {
        var generation = 0
        compose.runOnUiThread { generation = captureHost().sourceCaptureGeneration }
        return generation
    }

    private fun waitForCapture() {
        compose.waitUntil(10_000) { captureGeneration() > 0 }
    }

    private fun startHost() {
        compose.setContent {
            TestTheme {
                GlassCaptureHost(
                    modifier = Modifier.fillMaxSize(),
                    backdropMode = backdropMode.value,
                    sourceContent = {
                        Column {
                            Text(sourceText.value, fontSize = 18.sp)
                        }
                    },
                    overlayContent = {
                        Box(Modifier.fillMaxSize()) {
                            GlassSurface(surfaceId = "settle-probe") {
                                Box(Modifier.height(48.dp))
                            }
                        }
                    },
                )
            }
        }
    }

    @Composable
    private fun TestTheme(content: @Composable () -> Unit) {
        val colorScheme = lightColorScheme()
        val navController = rememberNavController()
        MaterialTheme(
            colorScheme = colorScheme,
            content = {
                CompositionLocalProvider(
                    LocalExtendedColors provides extendedColorSchemeFor(colorScheme, isDark = false),
                    LocalMainNavController provides navController,
                ) {
                    content()
                }
            },
        )
    }
}

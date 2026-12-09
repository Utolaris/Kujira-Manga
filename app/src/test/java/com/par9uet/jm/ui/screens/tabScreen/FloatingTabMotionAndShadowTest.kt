package com.par9uet.jm.ui.screens.tabScreen

import com.par9uet.jm.ui.glass.softGlassShadowTokens
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingTabMotionAndShadowTest {

    @Test
    fun `floatingTabStretch scales with horizontal velocity and caps at MaximumStretch`() {
        assertEquals(0f, floatingTabStretch(0f, 100f), 1e-4f)
        assertEquals(0f, floatingTabStretch(500f, 0f), 1e-4f)

        val mid = floatingTabStretch(400f, 100f)
        assertEquals(FloatingTabMotionDefaults.MaximumStretch * 0.5f, mid, 1e-4f)

        val capped = floatingTabStretch(5000f, 100f)
        assertEquals(FloatingTabMotionDefaults.MaximumStretch, capped, 1e-4f)
    }

    @Test
    fun `floatingTabTransformOriginX shifts toward motion direction and stays bounded`() {
        assertEquals(0.5f, floatingTabTransformOriginX(0f, 0f), 1e-4f)
        val right = floatingTabTransformOriginX(800f, FloatingTabMotionDefaults.MaximumStretch)
        val left = floatingTabTransformOriginX(-800f, FloatingTabMotionDefaults.MaximumStretch)
        assertTrue(right > 0.5f && right <= 0.85f)
        assertTrue(left < 0.5f && left >= 0.15f)
    }

    @Test
    fun `resolveFloatingTabTarget clamps and rounds cleanly`() {
        assertEquals(0, resolveFloatingTabTarget(-0.4f, 3))
        assertEquals(1, resolveFloatingTabTarget(0.6f, 3))
        assertEquals(2, resolveFloatingTabTarget(4.2f, 3))
    }

    @Test
    fun `floatingTabPanelDragFraction clamps to unit range`() {
        assertEquals(0f, floatingTabPanelDragFraction(50f, 0f), 1e-4f)
        assertEquals(0.5f, floatingTabPanelDragFraction(100f, 200f), 1e-4f)
        assertEquals(-1f, floatingTabPanelDragFraction(-500f, 200f), 1e-4f)
    }

    @Test
    fun `softGlassShadowTokens preserve three-lobe ordering in light and dark themes`() {
        for (dark in listOf(false, true)) {
            val tokens = softGlassShadowTokens(dark)
            assertTrue(tokens.ambientRadius > tokens.outerRadius)
            assertTrue(tokens.outerRadius > tokens.edgeRadius)
            assertTrue(tokens.ambientAlpha > 0f && tokens.outerAlpha > 0f && tokens.edgeAlpha > 0f)
        }
    }

    @Test
    fun `FloatingTabMotionState holds released drag position during spring settle without snapping back`() =
        kotlinx.coroutines.test.runTest {
            val state = FloatingTabMotionState(initialIndex = 0)
            val observedDuringSettle = mutableListOf<Float>()
            val frameClock = object : androidx.compose.runtime.MonotonicFrameClock {
                private var frameNanos = 0L
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    frameNanos += 16_000_000L
                    val result = onFrame(frameNanos)
                    observedDuringSettle += state.resolvedPosition(externalPosition = 0f)
                    return result
                }
            }
            state.startDrag(0f)
            state.dragTo(positionInTabs = 0.6f, tabCount = 3, velocityPxPerSecond = 200f)
            assertEquals(0.6f, state.resolvedPosition(externalPosition = 0f), 1e-4f)

            // Simulate releasing halfway while pager is still at 0f: settledPosition starts at 0.6f
            // and animates to 1f without ever snapping back to externalPosition (0f).
            kotlinx.coroutines.withContext(frameClock) {
                state.finishDragTo(targetIndex = 1)
            }

            assertTrue("Expected spring settle to run multiple frames", observedDuringSettle.size >= 3)
            assertTrue(
                "Expected capsule to stay near/above 0.6f during settle instead of snapping back to 0f: $observedDuringSettle",
                observedDuringSettle.all { it >= 0.59f },
            )
            assertEquals(false, state.isSettling)
            assertEquals(1f, state.settledPosition.value, 1e-3f)
            // Once settled, external Pager position takes over again.
            assertEquals(1.25f, state.resolvedPosition(externalPosition = 1.25f), 1e-4f)
        }
}

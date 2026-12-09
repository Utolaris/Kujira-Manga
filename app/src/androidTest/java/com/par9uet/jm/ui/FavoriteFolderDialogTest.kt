package com.par9uet.jm.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.par9uet.jm.ui.glass.GlassCaptureHost
import com.par9uet.jm.ui.interaction.BlockDetailDrag
import com.par9uet.jm.ui.interaction.CoverDetailTransition
import com.par9uet.jm.ui.interaction.CoverPose
import com.par9uet.jm.ui.interaction.DetailMotion
import com.par9uet.jm.ui.models.LocalDetailMotion
import com.par9uet.jm.ui.navigation.LocalMainNavController
import com.par9uet.jm.ui.screens.DetailIconAction
import com.par9uet.jm.ui.screens.FavoriteFolderDialog
import com.par9uet.jm.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FavoriteFolderDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun longPressOpensGlassPickerAndOneTapChoosesEvenAnEllipsizedName() {
        val longName = "这是我用来归档每一卷漫画与相关番外的收藏夹".repeat(12)
        val folders = mapOf(0 to "默认", 7 to longName) + (8..24).associateWith { "收藏夹 $it" }
        var taps = 0
        var chosenId: Int? = null
        var canvasMoved = false
        compose.setContent {
            CompositionLocalProvider(LocalMainNavController provides rememberNavController()) {
                AppTheme {
                    CoverDetailTransition("favorite-picker", null, {}) {
                        var showPicker by remember { mutableStateOf(false) }
                        val motion = LocalDetailMotion.current as DetailMotion
                        LaunchedEffect(motion) {
                            snapshotFlow { motion.pose }.collect { if (it != CoverPose()) canvasMoved = true }
                        }
                        BlockDetailDrag(showPicker)
                        GlassCaptureHost(
                            modifier = Modifier.fillMaxSize().testTag("detail-canvas"),
                            sourceContent = {
                                Surface(modifier = Modifier.fillMaxSize()) {
                                    Box(contentAlignment = Alignment.BottomCenter) {
                                        DetailIconAction(
                                            icon = Icons.Filled.FavoriteBorder,
                                            contentDescription = "收藏",
                                            size = 48.dp,
                                            onClick = { taps++ },
                                            onLongClick = { showPicker = true },
                                            onLongClickLabel = "选择收藏夹",
                                        )
                                    }
                                }
                            },
                            overlayContent = {
                                if (showPicker) FavoriteFolderDialog(
                                    folders = folders,
                                    moving = false,
                                    isLoading = false,
                                    isSubmitting = false,
                                    errorMessage = null,
                                    onChoose = {
                                        chosenId = it
                                        showPicker = false
                                    },
                                    onRetry = {},
                                    onDismiss = { showPicker = false },
                                )
                            },
                        )
                    }
                }
            }
        }
        val favorite = compose.onNodeWithContentDescription("收藏")
        favorite.performTouchInput { click() }
        compose.onNodeWithText("收藏到").assertDoesNotExist()
        favorite.performTouchInput { longClick() }
        compose.onNodeWithText("收藏到").assertIsDisplayed()
        val defaultBounds = compose.onNodeWithText("默认").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("取消").assertIsDisplayed()
        compose.onNodeWithText("收藏夹 24").assertDoesNotExist()

        val canvas = compose.onNodeWithTag("detail-canvas")
        val beforeDrag = canvas.fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("收藏到")
        title.performTouchInput {
            down(center)
            advanceEventTime(650)
            moveBy(Offset(0f, 90f))
            moveBy(Offset(0f, 90f))
            up()
        }
        assertEquals(beforeDrag, canvas.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertFalse(canvasMoved) }

        val layouts = mutableListOf<TextLayoutResult>()
        val longFolder = compose.onNodeWithText(longName, useUnmergedTree = true)
        assertTrue(defaultBounds.bottom <= longFolder.fetchSemanticsNode().boundsInRoot.top)
        longFolder.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(1))

        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("收藏夹 24"))
        compose.onNodeWithText("收藏夹 24").assertIsDisplayed()
        list.performScrollToNode(hasText(longName))
        compose.onNodeWithText(longName).performClick()
        compose.onNodeWithText("收藏到").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(7, chosenId)
        }

        favorite.performTouchInput { longClick() }
        compose.onNodeWithText("默认").performClick()
        compose.onNodeWithText("收藏到").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, chosenId) }
    }
}

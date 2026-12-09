package com.par9uet.jm.ui.screens.readScreen

import androidx.compose.ui.graphics.Color
import com.par9uet.jm.storage.ComicReadHistory
import com.par9uet.jm.ui.navigation.NavigationMotion
import com.par9uet.jm.ui.viewModel.resolveDownloadedLastReadChapterId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderNextChapterAndContinueTest {

    @Test
    fun `resolveDownloadedLastReadChapterId restores last chapter for multi-chapter and single-chapter downloads`() {
        val multiHistory = mapOf(
            1000 to ComicReadHistory(
                lastChapterId = 1002,
                readChapterIds = listOf(1001, 1002),
                lastPageIndex = 14,
                lastChapterPageCount = 24,
            ),
        )
        assertEquals(
            1002,
            resolveDownloadedLastReadChapterId(
                groupId = 1000,
                completeChapterIds = listOf(1001, 1002, 1003),
                history = multiHistory,
            ),
        )

        // When the most recently read online chapter is not downloaded, fall back to the latest
        // read chapter that is locally complete.
        val partialHistory = mapOf(
            1000 to ComicReadHistory(
                lastChapterId = 1004,
                readChapterIds = listOf(1001, 1002, 1004),
            ),
        )
        assertEquals(
            1002,
            resolveDownloadedLastReadChapterId(
                groupId = 1000,
                completeChapterIds = listOf(1001, 1002),
                history = partialHistory,
            ),
        )

        // Single-chapter comic saved under its own chapter id.
        val singleHistory = mapOf(
            2001 to ComicReadHistory(lastChapterId = 2001, readChapterIds = listOf(2001), lastPageIndex = 5, lastChapterPageCount = 20),
        )
        assertEquals(
            2001,
            resolveDownloadedLastReadChapterId(
                groupId = 2001,
                completeChapterIds = listOf(2001),
                history = singleHistory,
            ),
        )

        // Unread download returns null.
        assertNull(
            resolveDownloadedLastReadChapterId(
                groupId = 3000,
                completeChapterIds = listOf(3001),
                history = multiHistory,
            ),
        )
    }

    @Test
    fun `next chapter pull physics dampens monotonically and triggers once past threshold`() {
        assertEquals(0f, computeNextChapterPullProgress(0f, 300f), 1e-4f)
        assertEquals(0.5f, computeNextChapterPullProgress(150f, 300f), 1e-4f)
        assertEquals(1f, computeNextChapterPullProgress(500f, 300f), 1e-4f)

        val smallReveal = computeNextChapterRevealedPx(80f, 400f)
        val midReveal = computeNextChapterRevealedPx(240f, 400f)
        val largeReveal = computeNextChapterRevealedPx(1200f, 400f)
        assertTrue(smallReveal > 0f && smallReveal < midReveal)
        assertTrue(midReveal < largeReveal && largeReveal <= 400f)

        assertFalse(shouldTriggerNextChapter(299f, 300f, alreadyTriggered = false))
        assertTrue(shouldTriggerNextChapter(300f, 300f, alreadyTriggered = false))
        assertFalse(shouldTriggerNextChapter(450f, 300f, alreadyTriggered = true))
    }

    @Test
    fun `buildChapterReadRoute encodes horizontal, bottom-up, and top-down transitions`() {
        assertEquals(
            "localComicRead/1002",
            buildChapterReadRoute(chapterId = 1002, localOnly = true, direction = ChapterTransitionDirection.Horizontal),
        )
        assertEquals(
            "localComicRead/1002?transition=vertical",
            buildChapterReadRoute(chapterId = 1002, localOnly = true, direction = ChapterTransitionDirection.FromBottom),
        )
        assertEquals(
            "localComicRead/1001?transition=vertical_top",
            buildChapterReadRoute(chapterId = 1001, localOnly = true, direction = ChapterTransitionDirection.FromTop),
        )
        assertEquals(
            "comicRead/1002?historyId=1000",
            buildChapterReadRoute(chapterId = 1002, localOnly = false, seriesHistoryId = 1000, direction = ChapterTransitionDirection.Horizontal),
        )
        assertEquals(
            "comicRead/1002?historyId=1000&transition=vertical",
            buildChapterReadRoute(chapterId = 1002, localOnly = false, seriesHistoryId = 1000, direction = ChapterTransitionDirection.FromBottom),
        )
        assertEquals(
            "comicRead/1001?historyId=1000&transition=vertical_top",
            buildChapterReadRoute(chapterId = 1001, localOnly = false, seriesHistoryId = 1000, direction = ChapterTransitionDirection.FromTop),
        )
        assertEquals(
            "comicRead/1001?transition=vertical_top",
            buildChapterReadRoute(chapterId = 1001, localOnly = false, seriesHistoryId = null, direction = ChapterTransitionDirection.FromTop),
        )

        assertTrue(NavigationMotion.isVerticalFromBottomTransition(NavigationMotion.VerticalTransitionArg))
        assertFalse(NavigationMotion.isVerticalFromBottomTransition(NavigationMotion.VerticalFromTopTransitionArg))
        assertTrue(NavigationMotion.isVerticalFromTopTransition(NavigationMotion.VerticalFromTopTransitionArg))
        assertFalse(NavigationMotion.isVerticalFromTopTransition(NavigationMotion.VerticalTransitionArg))
        assertTrue(NavigationMotion.isVerticalTransition(NavigationMotion.VerticalTransitionArg))
        assertTrue(NavigationMotion.isVerticalTransition(NavigationMotion.VerticalFromTopTransitionArg))
        assertFalse(NavigationMotion.isVerticalTransition(NavigationMotion.HorizontalTransitionArg))
        assertFalse(NavigationMotion.isVerticalTransition(null))
    }

    @Test
    fun `readerContainerColors uses black-on-white in light mode and white-on-black in dark mode`() {
        val light = readerContainerColors(isDarkTheme = false)
        assertEquals(Color.White, light.background)
        assertEquals(Color.Black, light.content)

        val dark = readerContainerColors(isDarkTheme = true)
        assertEquals(Color.Black, dark.background)
        assertEquals(Color.White, dark.content)
    }
}

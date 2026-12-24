package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.session.ClipboardDetectionSession
import com.par9uet.jm.storage.ReaderResumeSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainContentCoordinatorTest {
    private val session = ClipboardDetectionSession()
    private val requests = mutableListOf<Int>()
    private val comic = Comic.create(888, "Example", emptyList())

    @Test fun `clipboard only looks up valid ids and dismisses both requested and canonical identifiers`() = runTest {
        val main = MainContentCoordinator(
            session,
            { id -> requests += id; NetWorkResult.Success(comic) },
            { error("unexpected resume") }, ToastManager(), StandardTestDispatcher(testScheduler),
        )
        main.observeClipboard(flowOf("", "JM12", "0-0-0", "999999999999", "JM123", "JM123"))
        assertEquals(listOf(123), requests)
        assertEquals(ClipboardPreview(123, comic), main.preview.value)
        main.dismissPreview()
        main.observeClipboard(flowOf("再看123", "JM888"))
        assertNull(main.preview.value)
        assertEquals(listOf(123), requests)
        main.observeClipboard(flowOf("JM567"))
        assertEquals(888, main.openPreview())
        assertNull(main.openPreview())
        assertTrue(session.shouldPrompt(567))
    }

    @Test fun `new clipboard value cancels an unfinished lookup without publishing the old result`() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val main = MainContentCoordinator(
            session,
            { id ->
                if (id == 123) {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                NetWorkResult.Success(comic)
            },
            { null }, ToastManager(), StandardTestDispatcher(testScheduler),
        )
        main.observeClipboard(flow {
            emit("JM123")
            started.await()
            emit("JM456")
        })
        assertTrue(cancelled.isCompleted)
        assertEquals(ClipboardPreview(456, comic), main.preview.value)
    }

    @Test fun `resume respects a restored route and any navigation during the read`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val routes = mutableListOf<String>()
            var route: String? = "comicDetail/{id}"
            var reads = 0
            val main = MainContentCoordinator(
                session, { error("unexpected lookup") },
                {
                    reads++
                    if (reads == 1) route = "download"
                    ReaderResumeSession(42, localOnly = reads == 2)
                },
                ToastManager(), dispatcher,
            )
            suspend fun restore() = main.restoreReading({ route }) { routes += it }
            restore()
            assertEquals(0, reads)
            route = "tab/home"
            restore()
            assertTrue(routes.isEmpty())
            route = null
            restore()
            route = "tab/{tabName}?"
            restore()
            assertEquals(listOf("localComicRead/42", "comicRead/42"), routes)
        } finally {
            Dispatchers.resetMain()
        }
    }
}

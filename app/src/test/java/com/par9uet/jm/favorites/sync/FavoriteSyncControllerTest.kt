package com.par9uet.jm.favorites.sync

import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.NetworkErrorKind
import com.par9uet.jm.favorites.TestFavoriteSession
import com.par9uet.jm.favorites.FakeConnectionMode
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.favorites.model.FavoriteSessionSnapshot
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertTrue
import com.par9uet.jm.favorites.model.FAVORITE_SCOPE_ALL
import com.par9uet.jm.favorites.model.FavoriteSyncProgress
import com.par9uet.jm.favorites.model.FavoriteSyncReport
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteSyncControllerTest {
    @Test fun `cooldown restores success but does not hide a later manual sync failure`() = runTest {
        val controller = controller(backgroundScope, TestFavoriteSession(), mutableListOf(),
            operation = { _, _, _, _ -> NetWorkResult.Error("offline") },
            lastSuccessfulSyncAt = { 1_000_000L })
        runCurrent()
        controller.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        assertTrue(controller.state.value.hasSynced)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertEquals("offline", controller.state.value.errorMessage)
        controller.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        assertFalse(controller.state.value.hasSynced)
        assertEquals("offline", controller.state.value.errorMessage)
    }

    @Test fun `success indicator resets for the next sync failure and account change`() = runTest {
        val session = TestFavoriteSession()
        val second = CompletableDeferred<Unit>()
        var calls = 0
        val controller = controller(backgroundScope, session, mutableListOf(), operation = { _, _, _, _ ->
            if (++calls == 1) success() else {
                second.await()
                NetWorkResult.Error("offline")
            }
        })
        assertFalse(controller.state.value.hasSynced)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertTrue(controller.state.value.hasSynced)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        assertTrue(controller.state.value.isSyncing)
        assertFalse(controller.state.value.hasSynced)
        runCurrent()
        second.complete(Unit)
        runCurrent()
        assertFalse(controller.state.value.hasSynced)
        controller.onExternalSyncSucceeded(session.snapshot())
        assertTrue(controller.state.value.hasSynced)
        session.switchAccount(8)
        runCurrent()
        assertFalse(controller.state.value.hasSynced)
    }

    @Test fun `external completion rejects local mode and stale accounts`() = runTest {
        val session = TestFavoriteSession()
        val mode = FakeConnectionMode(initialLocal = true)
        val controller = controller(backgroundScope, session, mutableListOf(),
            operation = { _, _, _, _ -> success() }, localMode = mode)
        val snapshot = session.snapshot()
        runCurrent()
        controller.onExternalSyncSucceeded(snapshot)
        assertFalse(controller.state.value.hasSynced)
        mode.setLocalModeEnabled(7, false)
        runCurrent()
        controller.onExternalSyncSucceeded(snapshot)
        assertTrue(controller.state.value.hasSynced)
        mode.setLocalModeEnabled(7, true)
        runCurrent()
        assertFalse(controller.state.value.hasSynced)
        mode.setLocalModeEnabled(7, false)
        session.switchAccount(8)
        runCurrent()
        controller.onExternalSyncSucceeded(snapshot)
        assertFalse(controller.state.value.hasSynced)
    }

    @Test
    fun `first login builds full cache and notifies only after success`() = runTest {
        val session = TestFavoriteSession()
        val gate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        var cacheReady = false
        var notifications = 0
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            gate.await()
            cacheReady = true
            success()
        }, hasFullSnapshot = { cacheReady }, onCacheInitialized = { notifications++ })

        controller.initializeForLogin()
        runCurrent()
        assertEquals(listOf(Request(7, FAVORITE_SCOPE_ALL, true)), requests)
        assertEquals(0, notifications)

        gate.complete(Unit)
        runCurrent()
        assertEquals(1, notifications)
        controller.initializeForLogin()
        runCurrent()
        assertEquals(1, requests.size)
        assertEquals(1, notifications)
    }

    @Test
    fun `first login waits for an existing sync then builds full cache`() = runTest {
        val session = TestFavoriteSession()
        val gate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        var notifications = 0
        val controller = controller(backgroundScope, session, requests, operation = { _, _, force, _ ->
            if (!force) gate.await()
            success()
        }, onCacheInitialized = { notifications++ })

        controller.request(FavoriteSyncRequestKind.MANUAL, folderId = 3)
        runCurrent()
        controller.initializeForLogin()
        runCurrent()
        assertEquals(listOf(Request(7, 3, false)), requests)

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(Request(7, 3, false), Request(7, FAVORITE_SCOPE_ALL, true)), requests)
        assertEquals(1, notifications)
    }

    @Test
    fun `failed initial cache build does not announce completion`() = runTest {
        val requests = mutableListOf<Request>()
        var notifications = 0
        val controller = controller(backgroundScope, TestFavoriteSession(), requests,
            operation = { _, _, _, _ -> NetWorkResult.Error("offline") },
            onCacheInitialized = { notifications++ })

        controller.initializeForLogin()
        runCurrent()

        assertEquals(listOf(Request(7, FAVORITE_SCOPE_ALL, true)), requests)
        assertEquals(0, notifications)
        assertFalse(controller.state.value.isSyncing)
    }

    @Test
    fun `account switch cancels initial cache completion message`() = runTest {
        val session = TestFavoriteSession()
        val gate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        var notifications = 0
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            gate.await()
            success()
        }, onCacheInitialized = { notifications++ })

        controller.initializeForLogin()
        runCurrent()
        session.switchAccount(8)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(Request(7, FAVORITE_SCOPE_ALL, true)), requests)
        assertEquals(0, notifications)
    }

    @Test
    fun `entering local mode cancels an active remote sync and rejects new requests`() = runTest {
        val session = TestFavoriteSession()
        val mode = FakeConnectionMode()
        val gate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            gate.await()
            success()
        }, localMode = mode)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertTrue(controller.state.value.isSyncing)
        mode.setLocalModeEnabled(7, true)
        runCurrent()
        assertFalse(controller.state.value.isSyncing)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertEquals(1, requests.size)
    }

    @Test
    fun `renewal retries auth failure only once and keeps sync active until finished`() = runTest {
        val session = TestFavoriteSession()
        val gate = CompletableDeferred<Unit>()
        var renewals = 0
        session.recovery = {
            renewals++
            gate.await()
            NetWorkResult.Success(Unit)
        }
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            NetWorkResult.Error("expired", kind = NetworkErrorKind.Authentication)
        })
        controller.request(FavoriteSyncRequestKind.MANUAL, folderId = 3)
        runCurrent()
        assertTrue(controller.state.value.isSyncing)
        assertEquals(null, controller.state.value.errorMessage)
        controller.request(FavoriteSyncRequestKind.MANUAL)
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, renewals)
        assertEquals(listOf(Request(7, 3, false), Request(7, 3, false)), requests)
        assertFalse(controller.state.value.isSyncing)
        assertEquals(NetworkErrorKind.Authentication, controller.state.value.errorKind)
    }

    @Test
    fun `network errors never trigger renewal and renewal network failure is reported accurately`() = runTest {
        val session = TestFavoriteSession()
        var renewals = 0
        session.recovery = {
            renewals++
            NetWorkResult.Error("offline", kind = NetworkErrorKind.Network)
        }
        var authFailure = false
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            NetWorkResult.Error("failed", kind = if (authFailure) NetworkErrorKind.Authentication else NetworkErrorKind.Network)
        })
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertEquals(0, renewals)
        authFailure = true
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertEquals(1, renewals)
        assertEquals(2, requests.size)
        assertEquals(NetworkErrorKind.Network, controller.state.value.errorKind)
        assertEquals("offline", controller.state.value.errorMessage)
        // 失败的续期也必须释放同步槽，否则收藏会永久停在「同步中」。
        // （原断言 `assertEquals(7, session.currentAccountId())` 只是复述替身构造值，
        //  控制器没有任何换账号路径能让它失败。）
        assertFalse(controller.state.value.isSyncing)
    }

    @Test
    fun `switching accounts during renewal prevents stale retry and error publication`() = runTest {
        val session = TestFavoriteSession()
        val gate = CompletableDeferred<Unit>()
        session.recovery = {
            withContext(NonCancellable) { gate.await() }
            NetWorkResult.Success(Unit)
        }
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            NetWorkResult.Error("expired", kind = NetworkErrorKind.Authentication)
        })
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        session.switchAccount(8)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, requests.size)
        assertFalse(controller.state.value.isSyncing)
        assertEquals(null, controller.state.value.errorMessage)
    }

    @Test
    fun `failure kind reaches UI and a successful retry clears it`() = runTest {
        var shouldFail = true
        val controller = controller(backgroundScope, TestFavoriteSession(), mutableListOf(), operation = { _, _, _, _ ->
            if (shouldFail) {
                NetWorkResult.Error("登录已失效，请重新登录后同步", kind = NetworkErrorKind.Authentication)
            } else {
                success()
            }
        })
        controller.request(FavoriteSyncRequestKind.FORCE)
        runCurrent()
        assertEquals(NetworkErrorKind.Authentication, controller.state.value.errorKind)
        // Controller 透传 syncOperation 返回的 message；分类文案由 toFavoriteSyncError 负责。
        assertTrue(
            "actual=${controller.state.value.errorMessage}",
            controller.state.value.errorMessage.orEmpty().contains("登录已失效"),
        )
        assertTrue(controller.state.value.isForceRefresh)
        shouldFail = false
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertEquals(null, controller.state.value.errorKind)
        assertEquals(null, controller.state.value.errorMessage)
    }

    private data class Request(
        val accountId: Int,
        val folderId: Int,
        val force: Boolean,
    )

    @Test
    fun `manual request bypasses the auto window but never overlaps`() = runTest {
        val session = TestFavoriteSession()
        val requests = mutableListOf<Request>()
        val gate = CompletableDeferred<Unit>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            gate.await()
            success()
        })

        controller.request(FavoriteSyncRequestKind.AUTO, folderId = 1)
        runCurrent()
        controller.request(FavoriteSyncRequestKind.MANUAL, folderId = 3)

        assertEquals(listOf(Request(7, 1, false)), requests)
        gate.complete(Unit)
        advanceUntilIdle()
        runCurrent()
        assertFalse(controller.state.value.isSyncing)
        controller.request(FavoriteSyncRequestKind.AUTO, folderId = 2)
        runCurrent()
        assertEquals(listOf(Request(7, 1, false)), requests)
        controller.request(FavoriteSyncRequestKind.MANUAL, folderId = 3)
        runCurrent()
        assertEquals(listOf(Request(7, 1, false), Request(7, 3, false)), requests)
    }

    @Test
    fun `force refresh bypasses the auto window and always uses all favorites`() = runTest {
        val session = TestFavoriteSession()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ -> success() })

        controller.request(FavoriteSyncRequestKind.AUTO, folderId = 4)
        runCurrent()
        controller.request(FavoriteSyncRequestKind.FORCE, folderId = 9)
        runCurrent()

        assertEquals(
            listOf(
                Request(7, 4, false),
                Request(7, FAVORITE_SCOPE_ALL, true),
            ),
            requests,
        )
    }

    @Test
    fun `all folders skip automatic sync for a minute after completion without trailing work`() = runTest {
        val session = TestFavoriteSession()
        val clock = longArrayOf(0L)
        val gate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests,
            operation = { _, _, _, _ -> gate.await(); success() },
            intervalMillis = 60_000L, timeSource = { clock[0] })

        controller.request(FavoriteSyncRequestKind.AUTO, 0)
        runCurrent()
        clock[0] = 90_000L
        controller.request(FavoriteSyncRequestKind.AUTO, 1)
        runCurrent()
        assertEquals(listOf(Request(7, 0, false)), requests)
        gate.complete(Unit)
        runCurrent()
        clock[0] = 149_999L
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        assertEquals(1, requests.size)
        // Skipped entry requests do not create a timer that restarts a sync later.
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(1, requests.size)
        clock[0] = 150_000L
        controller.request(FavoriteSyncRequestKind.AUTO, 3)
        runCurrent()
        assertEquals(listOf(Request(7, 0, false), Request(7, 3, false)), requests)
    }

    @Test
    fun `manual and force completion also cool automatic requests across folders`() = runTest {
        val clock = longArrayOf(0L)
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, TestFavoriteSession(), requests,
            operation = { _, _, _, _ -> success() }, timeSource = { clock[0] })
        controller.request(FavoriteSyncRequestKind.MANUAL, 1)
        runCurrent()
        clock[0] = 50L
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        assertEquals(1, requests.size)
        controller.request(FavoriteSyncRequestKind.FORCE)
        runCurrent()
        clock[0] = 100L
        controller.request(FavoriteSyncRequestKind.AUTO, 3)
        runCurrent()
        assertEquals(2, requests.size)
        clock[0] = 150L
        controller.request(FavoriteSyncRequestKind.AUTO, 4)
        runCurrent()
        assertEquals(listOf(Request(7, 1, false), Request(7, 0, true), Request(7, 4, false)), requests)
    }

    @Test
    fun `durable completion is account scoped and protects controller reconstruction`() = runTest {
        val session = TestFavoriteSession()
        val clock = longArrayOf(1_000_000L)
        val requests = mutableListOf<Request>()
        val completed = mapOf(7 to clock[0])
        fun restarted() = controller(backgroundScope, session, requests,
            operation = { _, _, _, _ -> success() }, intervalMillis = 60_000L,
            wallTimeSource = { clock[0] }, lastSuccessfulSyncAt = { completed[it] })
        val first = restarted()
        first.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        assertTrue(requests.isEmpty())
        val second = restarted()
        second.request(FavoriteSyncRequestKind.AUTO, 3)
        runCurrent()
        assertTrue(requests.isEmpty())
        session.switchAccount(8)
        second.request(FavoriteSyncRequestKind.AUTO, 4)
        runCurrent()
        assertEquals(listOf(Request(8, 4, false)), requests)
    }

    @Test
    fun `account change cancels a delayed cooldown lookup and cannot start the old request`() = runTest {
        val session = TestFavoriteSession()
        val readGate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests,
            operation = { _, _, _, _ -> success() },
            lastSuccessfulSyncAt = { withContext(NonCancellable) { readGate.await() }; null })
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        session.switchAccount(8)
        runCurrent()
        readGate.complete(Unit)
        runCurrent()
        assertTrue(requests.isEmpty())
        assertFalse(controller.state.value.isSyncing)
    }

    @Test
    fun `local mode round trip cannot revive an old automatic cooldown lookup`() = runTest {
        val mode = FakeConnectionMode()
        val readGate = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, TestFavoriteSession(), requests,
            operation = { _, _, _, _ -> success() }, localMode = mode,
            lastSuccessfulSyncAt = { withContext(NonCancellable) { readGate.await() }; null })
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        mode.setLocalModeEnabled(7, true)
        runCurrent()
        mode.setLocalModeEnabled(7, false)
        runCurrent()
        readGate.complete(Unit)
        runCurrent()
        assertTrue(requests.isEmpty())
        controller.request(FavoriteSyncRequestKind.AUTO, 3)
        runCurrent()
        assertEquals(listOf(Request(7, 3, false)), requests)
    }

    @Test
    fun `failed cooldown lookup skips safely and a new request can retry`() = runTest {
        val requests = mutableListOf<Request>()
        var reads = 0
        val controller = controller(backgroundScope, TestFavoriteSession(), requests,
            operation = { _, _, _, _ -> success() },
            lastSuccessfulSyncAt = { if (++reads == 1) error("storage unavailable"); null })
        controller.request(FavoriteSyncRequestKind.AUTO, 1)
        runCurrent()
        assertTrue(requests.isEmpty())
        assertFalse(controller.state.value.isSyncing)
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        assertEquals(listOf(Request(7, 2, false)), requests)
    }

    @Test
    fun `same account reauthentication retains the completed synchronization cooldown`() = runTest {
        val session = TestFavoriteSession()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ -> success() })
        controller.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        session.switchAccount(7)
        controller.request(FavoriteSyncRequestKind.AUTO, 3)
        runCurrent()
        assertEquals(listOf(Request(7, 0, false)), requests)
    }

    @Test
    fun `failed automatic synchronization can retry on a new request without a success cooldown`() = runTest {
        val requests = mutableListOf<Request>()
        var calls = 0
        val controller = controller(backgroundScope, TestFavoriteSession(), requests, operation = { _, _, _, _ ->
            if (++calls == 1) NetWorkResult.Error("offline") else success()
        })
        controller.request(FavoriteSyncRequestKind.AUTO, 1)
        runCurrent()
        assertFalse(controller.state.value.isSyncing)
        controller.request(FavoriteSyncRequestKind.AUTO, 2)
        runCurrent()
        assertEquals(listOf(Request(7, 1, false), Request(7, 2, false)), requests)
    }

    @Test
    fun `old uncancellable result cannot clear new sync after A B A switch`() = runTest {
        val session = TestFavoriteSession()
        val oldResult = CompletableDeferred<Unit>()
        val newResult = CompletableDeferred<Unit>()
        var calls = 0
        val controller = controller(backgroundScope, session, mutableListOf(), operation = { _, _, _, progress ->
            calls++
            if (calls == 1) {
                withContext(NonCancellable) {
                    oldResult.await()
                    progress(FavoriteSyncProgress(99, 100, "old"))
                }
            } else {
                newResult.await()
            }
            success()
        })
        controller.request(FavoriteSyncRequestKind.MANUAL, 1)
        runCurrent()
        session.switchAccount(8)
        runCurrent()
        session.switchAccount(7)
        // Request must observe the session even before the account collector runs.
        controller.request(FavoriteSyncRequestKind.FORCE)
        runCurrent()
        oldResult.complete(Unit)
        runCurrent()
        assertEquals(2, calls)
        assertTrue(controller.state.value.isSyncing)
        assertTrue(controller.state.value.isForceRefresh)
        assertEquals(0, controller.state.value.completed)
        newResult.complete(Unit)
        runCurrent()
        assertFalse(controller.state.value.isSyncing)
    }

    @Test
    fun `same account reauthentication invalidates in flight work`() = runTest {
        val session = TestFavoriteSession()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, session, requests, operation = { _, _, _, _ ->
            kotlinx.coroutines.awaitCancellation()
        })
        controller.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        session.switchAccount(7)
        controller.request(FavoriteSyncRequestKind.AUTO)
        runCurrent()
        assertEquals(2, requests.size)
        assertTrue(controller.state.value.isSyncing)
    }

    @Test
    fun `failed and cancelled operations release the sync slot`() = runTest {
        val session = TestFavoriteSession()
        var calls = 0
        val controller = controller(backgroundScope, session, mutableListOf(), operation = { _, _, _, _ ->
            calls++
            when (calls) {
                1 -> throw IllegalStateException("offline")
                2 -> throw CancellationException("cancelled")
                else -> success()
            }
        })
        controller.request(FavoriteSyncRequestKind.MANUAL)
        runCurrent()
        assertTrue(
            "actual=${controller.state.value.errorMessage}",
            controller.state.value.errorMessage.orEmpty().contains("offline"),
        )
        assertFalse(controller.state.value.isSyncing)
        repeat(2) {
            controller.request(FavoriteSyncRequestKind.MANUAL)
            runCurrent()
            assertFalse(controller.state.value.isSyncing)
        }
        assertEquals(3, calls)
    }

    @Test fun `await idle includes asynchronous cooldown lookup and the sync it schedules`() = runTest {
        val lookup = CompletableDeferred<Long?>()
        val sync = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val controller = controller(backgroundScope, TestFavoriteSession(), requests,
            operation = { _, _, _, _ -> sync.await(); success() },
            lastSuccessfulSyncAt = { lookup.await() })
        controller.request(FavoriteSyncRequestKind.AUTO)
        var finished = false
        val waiting = launch { controller.awaitIdle(); finished = true }
        runCurrent()
        assertFalse(controller.state.value.isSyncing)
        assertFalse(finished)
        lookup.complete(null); runCurrent()
        assertTrue(controller.state.value.isSyncing)
        assertFalse(finished)
        sync.complete(Unit); waiting.join()
        assertTrue(finished)
        assertEquals(1, requests.size)
    }

    private fun controller(
        applicationScope: CoroutineScope,
        session: TestFavoriteSession,
        requests: MutableList<Request>,
        operation: suspend (
            accountId: Int,
            folderId: Int,
            force: Boolean,
            onProgress: (FavoriteSyncProgress) -> Unit,
        ) -> NetWorkResult<FavoriteSyncReport>,
        intervalMillis: Long = 100L,
        timeSource: () -> Long = { 0L },
        localMode: ConnectionModeStatus = com.par9uet.jm.favorites.alwaysNetworkLocalModeStatus(),
        hasFullSnapshot: suspend (Int) -> Boolean = { false },
        onCacheInitialized: () -> Unit = {},
        lastSuccessfulSyncAt: suspend (Int) -> Long? = { null },
        wallTimeSource: () -> Long = { 1_000_000L },
    ): FavoriteSyncController = FavoriteSyncController(
        session,
        { snapshot: FavoriteSessionSnapshot, folder: Int, force: Boolean,
          progress: (FavoriteSyncProgress) -> Unit ->
            requests += Request(snapshot.accountId, folder, force)
            operation(snapshot.accountId, folder, force, progress)
        },
        applicationScope,
        localMode,
        FavoriteAutoSyncCoordinator(intervalMillis, timeSource, wallTimeSource),
        hasFullSnapshot,
        onCacheInitialized,
        lastSuccessfulSyncAt,
    )

    private fun success() = NetWorkResult.Success(
        FavoriteSyncReport(
            added = 0,
            removed = 0,
            changed = 0,
            unchanged = 0,
            metadataFetched = 0,
        )
    )
}

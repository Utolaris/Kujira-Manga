package com.par9uet.jm.favorites.usecase

import com.par9uet.jm.favorites.TestFavoriteSession
import com.par9uet.jm.favorites.data.FavoriteLocalSync
import com.par9uet.jm.favorites.data.FavoriteRemotePage
import com.par9uet.jm.favorites.data.FavoriteRemoteQuery
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.NetworkErrorKind
import com.par9uet.jm.core.network.AuthenticatedSessionRequiredException
import io.github.jukomu.jmcomic.api.exception.NetworkException
import io.github.jukomu.jmcomic.api.exception.ParseResponseException
import io.github.jukomu.jmcomic.api.exception.ResponseException
import com.par9uet.jm.favorites.data.FavoriteMetadataPayload
import com.par9uet.jm.favorites.data.FavoriteRemoteItem
import com.par9uet.jm.favorites.data.FavoriteSyncDelta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SyncFavoritesTest {
    @Test fun `large metadata batches use bounded workers and preserve comic order`() = runTest {
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote().apply {
            pageHandler = { _, _ -> FavoriteRemotePage(
                (1..1_000).map { FavoriteRemoteItem(it, "item $it") }, mapOf(0 to "全部"), 1_000, 1,
            ) }
            metadataHandler = { id ->
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                try {
                    kotlinx.coroutines.yield()
                    FavoriteMetadataPayload(id, "item", "", emptyList(), emptyList(), emptyList(), emptyList())
                } finally { active.decrementAndGet() }
            }
        }
        val result = SyncFavorites(remote, local, session) { 0L }.synchronize(session.snapshot())
        assertTrue(result is NetWorkResult.Success)
        assertEquals((1..1_000).toList(), local.appliedMetadata)
        assertTrue(peak.get() in 1..4)
        assertEquals(0, active.get())
    }

    @Test
    fun `network failures explain how to recover`() = runTest {
        val session = TestFavoriteSession()
        val remote = Remote().apply {
            pageHandler = { _, _ -> throw java.net.SocketTimeoutException("timeout") }
        }
        val result = SyncFavorites(remote, LocalSnapshot(), session) { 0L }
            .synchronize(session.snapshot()) as NetWorkResult.Error
        assertTrue(result.message.orEmpty().startsWith("网络连接失败，请检查网络后重试"))
        assertTrue(result.message.orEmpty().contains("timeout") || result.message.orEmpty().contains("SocketTimeout"))
        assertEquals(NetworkErrorKind.Network, result.kind)
    }

    @Test
    fun `force refresh preserves metadata failure reason`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote().apply {
            metadataHandler = { throw java.net.SocketTimeoutException("timeout") }
        }
        val result = SyncFavorites(remote, local, session) { 0L }
            .synchronize(session.snapshot(), force = true) as NetWorkResult.Error
        assertTrue(result.message.orEmpty().startsWith("网络连接失败，请检查网络后重试"))
        assertEquals(NetworkErrorKind.Network, result.kind)
        assertTrue(generateSequence(result.cause) { it.cause }.any { it is java.net.SocketTimeoutException })
        assertTrue(local.replacements.isEmpty())
    }

    @Test
    fun `sync keeps structured SDK failures and their original cause`() = runTest {
        val failures = listOf(
            NetworkException("offline") to NetworkErrorKind.Network,
            AuthenticatedSessionRequiredException() to NetworkErrorKind.Authentication,
            ResponseException("expired", 401) to NetworkErrorKind.Authentication,
            ResponseException("denied", 403) to NetworkErrorKind.Server,
            ResponseException("unavailable", 503) to NetworkErrorKind.Server,
            ParseResponseException("invalid payload") to NetworkErrorKind.Parsing,
            IllegalStateException("local write failed") to NetworkErrorKind.Unknown,
        )
        for ((failure, kind) in failures) {
            val session = TestFavoriteSession()
            val local = LocalSnapshot()
            val remote = Remote().apply { pageHandler = { _, _ -> throw failure } }
            val result = SyncFavorites(remote, local, session) { 0L }
                .synchronize(session.snapshot()) as NetWorkResult.Error
            assertEquals(kind, result.kind)
            // Coroutine stack recovery can add a copy above the original exception.
            assertTrue(generateSequence(result.cause) { it.cause }.any { it === failure })
            assertEquals((failure as? ResponseException)?.errorCode ?: -1, result.code)
            assertFalse(local.markedSuccessful)
        }
    }

    @Test
    fun `SDK wrapped cancellation is not reported as a sync error`() = runTest {
        val session = TestFavoriteSession()
        val cancellation = CancellationException("cancelled")
        val remote = Remote().apply {
            pageHandler = { _, _ -> throw NetworkException("interrupted", cancellation) }
        }
        try {
            SyncFavorites(remote, LocalSnapshot(), session) { 0L }.synchronize(session.snapshot())
            fail("Cancellation must propagate")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
    }

    private class LocalSnapshot : FavoriteLocalSync {
        override suspend fun hasFullSnapshot(accountId: Int): Boolean = false
        override suspend fun lastSuccessfulSyncAt(accountId: Int): Long? = null

        val replacements = mutableListOf<Pair<Int, List<Int>>>()
        var markedSuccessful = false
        var completedAt: Long? = null
        var onReplace: () -> Unit = {}
        val appliedMetadata = mutableListOf<Int>()
        override suspend fun replaceAllSnapshot(
            accountId: Int, remoteItems: List<FavoriteRemoteItem>, remoteFolders: Map<Int, String>,
            metadata: List<FavoriteMetadataPayload>, syncedAt: Long, forceRefreshedAt: Long,
            folderMemberships: Map<Int, List<Int>>, folderSnapshotStartedAt: Long,
        ) { replacements += accountId to remoteItems.map { it.albumId }; onReplace() }
        override suspend fun reconcileLightweightSnapshot(
            accountId: Int, scopeFolderId: Int, remoteItems: List<FavoriteRemoteItem>,
            remoteFolders: Map<Int, String>, syncedAt: Long, folderSnapshotStartedAt: Long,
        ) = FavoriteSyncDelta(0, 0, 0, remoteItems.size, remoteItems.map { it.albumId })
        override suspend fun applyMetadata(accountId: Int, payload: FavoriteMetadataPayload, syncedAt: Long) {
            appliedMetadata += payload.albumId
        }
        override suspend fun markSyncSuccess(accountId: Int, scopeFolderId: Int, syncedAt: Long) { markedSuccessful = true; completedAt = syncedAt }
    }

    private class Remote : FavoriteRemoteQuery {
        var pageHandler: suspend (Int, Int) -> FavoriteRemotePage = { _, _ -> page() }
        var metadataHandler: suspend (Int) -> FavoriteMetadataPayload = { id ->
            FavoriteMetadataPayload(id, "item", "", emptyList(), emptyList(), emptyList(), emptyList())
        }
        override suspend fun getFavorites(folderId: Int, page: Int) = pageHandler(folderId, page)
        override suspend fun getMetadata(albumId: Int) = metadataHandler(albumId)
    }

    @Test
    fun `account switch stops paging before requesting another accounts data`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote()
        var pages = 0
        remote.pageHandler = { _, _ ->
            pages++
            page(totalPages = 2)
        }
        // 会话转换在绑定批次内不可能生效（真实实现由 boundRemoteGate 串行化），
        // 只能在绑定块释放之后排进去。第一页取回后立刻切账号，第二页就拿不到绑定会话。
        session.afterNextBound = { session.switchAccount(8) }
        val sync = SyncFavorites(remote, local, session) { 0L }
        val result = sync.synchronize(session.snapshot(), force = true)
        assertTrue(result is NetWorkResult.Error)
        assertEquals(1, pages)
        assertTrue(local.replacements.isEmpty())
    }

    @Test
    fun `A B A during a page cannot commit the old snapshot`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote()
        remote.pageHandler = { _, _ -> page() }
        // 账号回到 A，但 generation 已前进两次：只比 accountId 会误判成「还是当前会话」。
        session.afterNextBound = {
            session.switchAccount(8)
            session.switchAccount(7)
        }
        val sync = SyncFavorites(remote, local, session) { 0L }
        val result = sync.synchronize(session.snapshot(), force = true)
        assertTrue(result is NetWorkResult.Error)
        assertTrue(local.replacements.isEmpty())
    }

    @Test
    fun `force refresh commits only a complete snapshot and always reads all folders`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote()
        val requestedFolders = mutableListOf<Int>()
        remote.pageHandler = { folder, _ -> requestedFolders += folder; page() }
        val sync = SyncFavorites(remote, local, session) { 0L }
        assertTrue(sync.synchronize(session.snapshot(), folderId = 9, force = true) is NetWorkResult.Success)
        assertEquals(listOf(0), requestedFolders)
        assertEquals(listOf(7 to listOf(11)), local.replacements)

        remote.metadataHandler = { error("offline") }
        assertTrue(sync.synchronize(session.snapshot(), force = true) is NetWorkResult.Error)
        assertEquals(1, local.replacements.size)
    }

    @Test
    fun `metadata cancellation propagates without marking sync successful`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote().apply { metadataHandler = { throw CancellationException("cancelled") } }
        val sync = SyncFavorites(remote, local, session) { 0L }
        try {
            sync.synchronize(session.snapshot())
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertFalse(local.markedSuccessful)
        }
    }

    @Test
    fun `A B A during metadata cannot replace the account snapshot`() = runTest {
        val session = TestFavoriteSession()
        val local = LocalSnapshot()
        val remote = Remote().apply {
            metadataHandler = { id ->
                session.switchAccount(8)
                session.switchAccount(7)
                FavoriteMetadataPayload(id, "item", "", emptyList(), emptyList(), emptyList(), emptyList())
            }
        }
        val sync = SyncFavorites(remote, local, session) { 0L }
        assertTrue(sync.synchronize(session.snapshot(), force = true) is NetWorkResult.Error)
        assertTrue(local.replacements.isEmpty())
    }

    @Test
    fun `lightweight completion time is recorded after slow metadata finishes`() = runTest {
        var clock = 1_000L
        val local = LocalSnapshot()
        val session = TestFavoriteSession()
        val remote = Remote().apply {
            metadataHandler = { id ->
                clock = 90_000L
                FavoriteMetadataPayload(id, "item", "", emptyList(), emptyList(), emptyList(), emptyList())
            }
        }
        val sync = SyncFavorites(remote, local, session, wallTimeMillis = { clock }, elapsedRealtime = { 0L })
        assertTrue(sync.synchronize(session.snapshot()) is NetWorkResult.Success)
        assertEquals(90_000L, local.completedAt)
    }

    @Test
    fun `full refresh completion time is recorded after the snapshot commit`() = runTest {
        var clock = 1_000L
        val local = LocalSnapshot().apply { onReplace = { clock = 120_000L } }
        val session = TestFavoriteSession()
        val sync = SyncFavorites(Remote(), local, session, wallTimeMillis = { clock }, elapsedRealtime = { 0L })
        assertTrue(sync.synchronize(session.snapshot(), force = true) is NetWorkResult.Success)
        assertEquals(120_000L, local.completedAt)
    }

    companion object {
        private fun page(totalPages: Int = 1) = FavoriteRemotePage(
            items = listOf(FavoriteRemoteItem(11, "item")),
            folders = mapOf(0 to "全部"), totalItems = 1, totalPages = totalPages,
        )
    }
}

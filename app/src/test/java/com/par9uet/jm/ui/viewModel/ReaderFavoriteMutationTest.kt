package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.database.dao.DownloadComicDao
import com.par9uet.jm.download.DownloadWorkScheduler
import com.par9uet.jm.download.RecordingDownloadDao
import com.par9uet.jm.download.atom.DownloadFiles
import com.par9uet.jm.download.coordinator.DownloadManager
import com.par9uet.jm.download.molecule.DownloadTaskOperations
import com.par9uet.jm.download.testDownloadCoordinator
import com.par9uet.jm.favorites.data.FavoriteLocalMutation
import com.par9uet.jm.favorites.data.FavoriteRemoteMutation
import com.par9uet.jm.favorites.data.FavoriteRemoteQuery
import com.par9uet.jm.favorites.model.FavoriteLocalQuery
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.model.FavoriteSessionSnapshot
import com.par9uet.jm.favorites.usecase.CollectFavorite
import com.par9uet.jm.favorites.usecase.LoadFavoriteFolderChoices
import com.par9uet.jm.favorites.usecase.MoveFavorites
import com.par9uet.jm.favorites.usecase.LocalFavoriteOperationGate
import com.par9uet.jm.favorites.usecase.ObserveLocalFavorite
import com.par9uet.jm.favorites.usecase.UncollectFavorites
import com.par9uet.jm.reader.ReaderPagePipeline
import com.par9uet.jm.reader.atom.LocalChapterFiles
import com.par9uet.jm.reader.molecule.LoadLocalChapter
import com.par9uet.jm.repository.ComicRepository
import com.par9uet.jm.session.NightLocalModePrompt
import com.par9uet.jm.session.SessionReadinessHolder
import com.par9uet.jm.session.UserManager
import com.par9uet.jm.session.UserRepository
import com.par9uet.jm.storage.ComicReadHistory
import com.par9uet.jm.storage.ConnectionModeEditor
import com.par9uet.jm.storage.ConnectionModePreferences
import com.par9uet.jm.storage.CookieStorage
import com.par9uet.jm.storage.LocalBrowseHistoryEntry
import com.par9uet.jm.storage.LocalBrowseHistoryManager
import com.par9uet.jm.storage.LocalBrowseHistoryStore
import com.par9uet.jm.storage.LocalFavoriteChange
import com.par9uet.jm.storage.LocalFavoriteChangeManager
import com.par9uet.jm.storage.LocalFavoriteChangeStore
import com.par9uet.jm.storage.ReadHistoryManager
import com.par9uet.jm.storage.ReadHistoryStore
import com.par9uet.jm.storage.ReaderPreferences
import com.par9uet.jm.storage.ReaderResumeManager
import com.par9uet.jm.storage.ReaderResumePersistence
import com.par9uet.jm.storage.ReaderResumeSession
import com.par9uet.jm.storage.UserStorage
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderFavoriteMutationTest {
    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun `reader updates local favorites and rejects duplicate or stale actions`() = runTest {
        val identity = MutableStateFlow(FavoriteSessionSnapshot(42, 0))
        val session = object : FavoriteSession {
            override val sessionFlow = identity
            override val accountIdFlow = identity.map { it.accountId }
            override fun currentAccountId() = identity.value.accountId
            override fun snapshot() = identity.value
            override fun isCurrent(snapshot: FavoriteSessionSnapshot) = snapshot == identity.value
            override suspend fun <T> withCurrentSession(snapshot: FavoriteSessionSnapshot, block: suspend () -> T): T? =
                if (isCurrent(snapshot)) block() else null
        }
        val local = MutableStateFlow<Set<Pair<Int, Int>>>(emptySet())
        var toggles = 0
        val placed = mutableListOf<Pair<Int, Int>>()
        var switchAccount = false
        val remote = proxy<FavoriteRemoteMutation> { name, args ->
            if (name == "moveComicToFolder") placed += (args[0] as Int) to (args[1] as Int)
            else toggles++
            if (switchAccount) identity.value = FavoriteSessionSnapshot(43, 1)
            NetWorkResult.Success(Unit)
        }
        val mutations = proxy<FavoriteLocalMutation> { name, args ->
            when (name) {
                "addFromComic" -> local.value += (args[0] as Int) to (args[1] as Comic).id
                "remove" -> {
                    val next = local.value.toMutableSet()
                    (args[1] as Collection<*>).forEach { next -= (args[0] as Int) to (it as Int) }
                    local.value = next
                }
                else -> error("Unexpected mutation: $name")
            }
            Unit
        }
        val localQuery = proxy<FavoriteLocalQuery> { name, args ->
            when (name) {
                "observeIsFavorite" -> {
                    val accountId = args[0] as Int
                    val albumId = args[1] as Int
                    local.map { collected -> collected.contains(accountId to albumId) }
                }
                "getCachedFolders" -> mapOf("5" to "稍后看")
                else -> error("Unexpected local query: $name")
            }
        }
        val repository = proxy<ComicRepository> { name, _ ->
            check(name == "getComicDetail") { "Reader bypassed favorite use cases: $name" }
            NetWorkResult.Success(Comic.create(11, "Reader test", listOf("Author")))
        }
        val connectionMode = object : ConnectionModePreferences {
            override val localModeAccountIds = MutableStateFlow<List<Int>>(emptyList())
            override val localModeEnteredAtByAccount = MutableStateFlow<Map<Int, Long>>(emptyMap())
        }
        val modeStatus = object : ConnectionModeStatus {
            override val isLocalMode = false
            override val isLocalModeFlow = MutableStateFlow(false)
        }
        val promptEditor = object : ConnectionModeEditor {
            override fun setLocalModeEnabled(accountId: Int, enabled: Boolean) = true
            override fun nightLocalModePromptDate() = ""
            override fun setNightLocalModePromptDate(date: String) = true
        }
        val localChanges = LocalFavoriteChangeManager(object : LocalFavoriteChangeStore {
            override fun getOrNull(): List<LocalFavoriteChange> = emptyList()
            override fun set(items: List<LocalFavoriteChange>) = true
        })
        val localBrowseHistory = LocalBrowseHistoryManager(object : LocalBrowseHistoryStore {
            override fun getOrNull(): List<LocalBrowseHistoryEntry> = emptyList()
            override fun set(entries: List<LocalBrowseHistoryEntry>) = true
        })
        val userManager = UserManager(
            proxy<UserStorage> { _, _ -> error("No user storage expected") },
            proxy<CookieStorage> { _, _ -> error("No cookie storage expected") },
            proxy<UserRepository> { _, _ -> error("No user repository expected") },
            SessionReadinessHolder(),
            NightLocalModePrompt(connectionMode, promptEditor),
            connectionMode,
        )
        val readerPreferences = object : ReaderPreferences {
            override val readMode = MutableStateFlow("scroll")
            override val readTapMode = MutableStateFlow("default")
            override val prefetchCount = MutableStateFlow(3)
        }
        val readHistoryManager = ReadHistoryManager(
            object : ReadHistoryStore {
                private var data: Map<Int, ComicReadHistory> = emptyMap()
                override fun getOrNull(): Map<Int, ComicReadHistory> = data
                override fun set(history: Map<Int, ComicReadHistory>) { data = history }
            },
            backgroundScope,
        )
        val resumeManager = ReaderResumeManager(object : ReaderResumePersistence {
            override fun save(session: ReaderResumeSession) = Unit
            override fun load(): ReaderResumeSession? = null
            override fun clear() = Unit
        })
        val toastManager = ToastManager()
        val downloadDao = RecordingDownloadDao()
        val downloadManager = DownloadManager(
            DownloadTaskOperations(downloadDao, DownloadFiles()),
            kotlinx.coroutines.CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()),
            toastManager,
            proxy<DownloadWorkScheduler> { _, _ -> Unit },
            testDownloadCoordinator(downloadDao),
        )
        val localOperationGate = LocalFavoriteOperationGate()
        val viewModel = ComicReadViewModel(
            repository,
            proxy<ReaderPagePipeline> { name, _ ->
                if (name == "getNetworkGeneration") MutableStateFlow(0L)
                else error("Unexpected pipeline call: $name")
            },
            readerPreferences,
            LoadLocalChapter(
                proxy<DownloadComicDao> { _, _ -> error("No download query expected") },
                LocalChapterFiles { _, _ -> error("No local read expected") },
            ),
            toastManager,
            readHistoryManager,
            session,
            ObserveLocalFavorite(localQuery, session),
            CollectFavorite(remote, mutations, session, modeStatus, localChanges, localOperationGate),
            UncollectFavorites(remote, mutations, session, modeStatus, localChanges, localOperationGate),
            downloadManager,
            userManager,
            resumeManager,
            modeStatus,
            localBrowseHistory,
            LoadFavoriteFolderChoices(
                localQuery,
                proxy<FavoriteRemoteQuery> { _, _ -> error("No remote fetch with cached folders") },
                session,
                mutations,
            ),
            MoveFavorites(remote, mutations, session, modeStatus, localOperationGate),
        )
        viewModel.getComicDetail(11)
        viewModel.collect(11)
        viewModel.collect(11)
        assertEquals(setOf(42 to 11), local.value)
        assertTrue(viewModel.comicDetailState.value.data!!.isCollect)
        assertEquals(1, toggles)
        viewModel.unCollect(11)
        assertTrue(local.value.isEmpty())
        assertFalse(viewModel.comicDetailState.value.data!!.isCollect)
        assertEquals(2, toggles)

        viewModel.openFavoriteFolderPicker(11)
        assertEquals(listOf(0, 5), viewModel.favoriteFolderPicker.value?.folders?.keys?.toList())
        viewModel.collectToFolder(11, 5)
        assertEquals(listOf(11 to 5), placed)
        assertEquals(2, toggles)
        assertTrue(viewModel.comicDetailState.value.data!!.isCollect)
        assertNull(viewModel.favoriteFolderPicker.value)
        viewModel.unCollect(11)

        switchAccount = true
        viewModel.collect(11)
        assertTrue(local.value.isEmpty())
        assertFalse(viewModel.comicDetailState.value.data!!.isCollect)
    }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args.orEmpty())
        } as T
}

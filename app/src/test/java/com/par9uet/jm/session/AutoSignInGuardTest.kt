package com.par9uet.jm.session

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.User
import com.par9uet.jm.core.network.AuthAttemptOrigin
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.ActionResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.CommentPage
import com.par9uet.jm.repository.impl.parseDailyCheckInActionResult
import com.par9uet.jm.repository.impl.parseDailyCheckInDateMap
import com.par9uet.jm.storage.ConnectionModeEditor
import com.par9uet.jm.storage.ConnectionModePreferences
import com.par9uet.jm.storage.CookieStorage
import com.par9uet.jm.storage.UserStorage
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInRecordItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Cookie
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class AutoSignInGuardTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `parseDailyCheckInDateMap maps by item date instead of shifting on empty padding cells`() {
        val record = listOf(
            listOf(
                JmDailyCheckInRecordItem("", null, false),
                JmDailyCheckInRecordItem("", null, false),
                JmDailyCheckInRecordItem("1", true, false),
                JmDailyCheckInRecordItem("2026-12-02", false, true),
            )
        )

        val map = parseDailyCheckInDateMap(record)

        assertEquals(true, map[1]?.isSign)
        assertEquals(false, map[2]?.isSign)
        assertEquals(true, map[2]?.hasExtraBonus)
        assertEquals(null, map[3])
    }

    @Test
    fun `parseDailyCheckInActionResult detects already signed in both traditional and simplified Chinese`() {
        val trad = parseDailyCheckInActionResult("""{"msg":"您今天已經簽到過了"}""")
        assertFalse(trad.isSuccess)
        assertEquals("您今天已經簽到過了", trad.message)

        val simp = parseDailyCheckInActionResult("""{"msg":"今日已签到过"}""")
        assertFalse(simp.isSuccess)

        val ok = parseDailyCheckInActionResult("""{"msg":"簽到成功"}""")
        assertTrue(ok.isSuccess)
        assertEquals("簽到成功", ok.message)
    }

    @Test
    fun `autoSignInIfNeeded signs in once per day and suppresses duplicate toasts`() = runTest {
        val repo = FakeSignInRepository(
            signData = SignInData(
                dailyId = 99,
                threeDaysCoin = 0,
                threeDaysExp = 0,
                sevenDaysCoin = 0,
                sevenDaysExp = 0,
                eventName = "test",
                currentProgress = "0",
                dateMap = mapOf(1 to SignInData.SignInDataDateMapValue(isSign = false, hasExtraBonus = false)),
            ),
            signInResult = NetWorkResult.Success(ActionResult(isSuccess = true, message = "签到成功")),
        )
        val manager = createManager(repo)
        val toastManager = ToastManager()
        val toasts = mutableListOf<String>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            toastManager.message.collect { toasts += it }
        }
        val signedDates = mutableMapOf<Int, String>()
        val today = LocalDate.of(2026, 12, 1)

        // First launch: signs in, records today's date, and shows toast once.
        manager.autoSignInIfNeeded(
            enabled = true,
            toastManager = toastManager,
            alreadySignedToday = { uid, key -> signedDates[uid] == key },
            onSignedToday = { uid, key -> signedDates[uid] = key },
            todayDate = { today },
        )
        assertEquals(1, repo.getSignDataCalls)
        assertEquals(1, repo.signInCalls)
        assertEquals("2026-12-01", signedDates[42])
        assertEquals(listOf("签到成功"), toasts)

        // Second launch same day: skips network calls and shows no duplicate toast.
        manager.autoSignInIfNeeded(
            enabled = true,
            toastManager = toastManager,
            alreadySignedToday = { uid, key -> signedDates[uid] == key },
            onSignedToday = { uid, key -> signedDates[uid] = key },
            todayDate = { today },
        )
        assertEquals(1, repo.getSignDataCalls)
        assertEquals(1, repo.signInCalls)
        assertEquals(listOf("签到成功"), toasts)
        collectJob.cancel()
    }

    @Test
    fun `autoSignInIfNeeded records date and skips toast when already signed remotely`() = runTest {
        val repo = FakeSignInRepository(
            signData = SignInData(
                dailyId = 99,
                threeDaysCoin = 0,
                threeDaysExp = 0,
                sevenDaysCoin = 0,
                sevenDaysExp = 0,
                eventName = "test",
                currentProgress = "1",
                dateMap = mapOf(1 to SignInData.SignInDataDateMapValue(isSign = true, hasExtraBonus = false)),
            ),
            signInResult = NetWorkResult.Success(ActionResult(isSuccess = true, message = "签到成功")),
        )
        val manager = createManager(repo)
        val toastManager = ToastManager()
        val toasts = mutableListOf<String>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            toastManager.message.collect { toasts += it }
        }
        val signedDates = mutableMapOf<Int, String>()
        val today = LocalDate.of(2026, 12, 1)

        manager.autoSignInIfNeeded(
            enabled = true,
            toastManager = toastManager,
            alreadySignedToday = { uid, key -> signedDates[uid] == key },
            onSignedToday = { uid, key -> signedDates[uid] = key },
            todayDate = { today },
        )

        assertEquals(1, repo.getSignDataCalls)
        assertEquals(0, repo.signInCalls)
        assertEquals("2026-12-01", signedDates[42])
        assertTrue(toasts.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `autoSignInIfNeeded suppresses toast when signIn response reports already signed`() = runTest {
        val repo = FakeSignInRepository(
            signData = SignInData(
                dailyId = 99,
                threeDaysCoin = 0,
                threeDaysExp = 0,
                sevenDaysCoin = 0,
                sevenDaysExp = 0,
                eventName = "test",
                currentProgress = "0",
                dateMap = mapOf(1 to SignInData.SignInDataDateMapValue(isSign = false, hasExtraBonus = false)),
            ),
            signInResult = NetWorkResult.Success(ActionResult(isSuccess = false, message = "您今天已經簽到過了")),
        )
        val manager = createManager(repo)
        val toastManager = ToastManager()
        val toasts = mutableListOf<String>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            toastManager.message.collect { toasts += it }
        }
        val signedDates = mutableMapOf<Int, String>()
        val today = LocalDate.of(2026, 12, 1)

        manager.autoSignInIfNeeded(
            enabled = true,
            toastManager = toastManager,
            alreadySignedToday = { uid, key -> signedDates[uid] == key },
            onSignedToday = { uid, key -> signedDates[uid] = key },
            todayDate = { today },
        )

        assertEquals(1, repo.signInCalls)
        assertEquals("2026-12-01", signedDates[42])
        assertTrue(toasts.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `parseDailyCheckInEnvelope and ActionResult reject missing data, bad ciphertext, and failure body`() {
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            com.par9uet.jm.repository.impl.parseDailyCheckInEnvelope("""{"code":200}""", "1796029070", 200)
        }
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            com.par9uet.jm.repository.impl.parseDailyCheckInEnvelope(
                """{"code":200,"data":"not-valid-ciphertext!!!"}""",
                "1796029070",
                200,
            )
        }
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            parseDailyCheckInActionResult("""{"msg":"签到失败，请稍后重试"}""")
        }
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            parseDailyCheckInActionResult("""{"status":"fail","msg":""}""")
        }
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            parseDailyCheckInActionResult("""{"status":"false","coin":null}""")
        }
        org.junit.Assert.assertThrows(io.github.jukomu.jmcomic.api.exception.ResponseException::class.java) {
            parseDailyCheckInActionResult("""{"coin":null,"exp":""}""")
        }
    }

    @Test
    fun `autoSignInIfNeeded does not persist signed date on unconfirmed non-success result`() = runTest {
        val repo = FakeSignInRepository(
            signData = SignInData(
                dailyId = 99,
                threeDaysCoin = 0,
                threeDaysExp = 0,
                sevenDaysCoin = 0,
                sevenDaysExp = 0,
                eventName = "test",
                currentProgress = "0",
                dateMap = mapOf(1 to SignInData.SignInDataDateMapValue(isSign = false, hasExtraBonus = false)),
            ),
            signInResult = NetWorkResult.Success(ActionResult(isSuccess = false, message = "服务器繁忙，请重试")),
        )
        val manager = createManager(repo)
        val toastManager = ToastManager()
        val signedDates = mutableMapOf<Int, String>()
        val today = LocalDate.of(2026, 12, 1)

        manager.autoSignInIfNeeded(
            enabled = true,
            toastManager = toastManager,
            alreadySignedToday = { uid, key -> signedDates[uid] == key },
            onSignedToday = { uid, key -> signedDates[uid] = key },
            todayDate = { today },
        )

        assertEquals(1, repo.signInCalls)
        assertEquals(null, signedDates[42])
    }

    private fun createManager(repo: UserRepository): UserManager {
        val mode = FakeConnectionMode()
        return UserManager(
            userStorage = FakeUserStorage(
                User.create().copy(id = 42, username = "alice", password = "secret")
            ),
            cookieStorage = FakeCookieStorage(),
            userRepository = repo,
            sessionReadinessHolder = SessionReadinessHolder(),
            nightLocalModePrompt = NightLocalModePrompt(mode, mode),
            connectionMode = mode,
        )
    }

    private class FakeSignInRepository(
        private val signData: SignInData,
        private val signInResult: NetWorkResult<ActionResult>,
    ) : UserRepository {
        var getSignDataCalls = 0
        var signInCalls = 0

        override suspend fun login(username: String, password: String): NetWorkResult<CandidateSession> =
            error("unused")

        override suspend fun verifyLogin(
            username: String,
            password: String,
            origin: AuthAttemptOrigin,
        ): NetWorkResult<CandidateSession> = error("unused")

        override suspend fun probeActiveSession(): NetWorkResult<Unit> = NetWorkResult.Success(Unit)

        override fun activateVerifiedSession(verified: CandidateSession, identity: User): Boolean = true

        override fun clearSession() = Unit

        override suspend fun getHistoryComicList(): NetWorkResult<List<Comic>> = NetWorkResult.Success(emptyList())

        override suspend fun deleteHistoryComic(id: Int): NetWorkResult<Unit> = NetWorkResult.Success(Unit)

        override suspend fun getHistoryCommentList(page: Int, userId: Int): NetWorkResult<CommentPage> =
            error("unused")

        override suspend fun getSignData(userId: Int): NetWorkResult<SignInData> {
            getSignDataCalls++
            return NetWorkResult.Success(signData)
        }

        override suspend fun signIn(userId: Int, dailyId: Int): NetWorkResult<ActionResult> {
            signInCalls++
            return signInResult
        }
    }

    private class FakeUserStorage(private var user: User) : UserStorage {
        override fun get(): User = user
        override fun getOrNull(): User = user
        override fun set(user: User) {
            this.user = user
        }
        override fun remove() {
            this.user = User.create()
        }
        override fun sessionCommitted(user: User) {
            this.user = user
        }
    }

    private class FakeCookieStorage : CookieStorage {
        override val state = MutableStateFlow<List<Cookie>?>(emptyList())
        override fun get(): List<Cookie> = emptyList()
        override fun getOrNull(): List<Cookie> = emptyList()
        override fun set(cookieStore: List<Cookie>): Boolean = true
        override fun remove() = Unit
        override fun bearerToken(): String? = null
        override fun isBoundToAccount(accountId: Int): Boolean = true
        override fun setAuthenticatedSession(
            cookieStore: List<Cookie>,
            bearerToken: String?,
            identity: User,
        ): Boolean = true
        override fun clearSession(): Boolean = true
    }

    private class FakeConnectionMode : ConnectionModePreferences, ConnectionModeEditor {
        override val localModeAccountIds = MutableStateFlow<List<Int>>(emptyList())
        override val localModeEnteredAtByAccount = MutableStateFlow<Map<Int, Long>>(emptyMap())
        private var promptDate = ""
        override fun setLocalModeEnabled(accountId: Int, enabled: Boolean): Boolean = true
        override fun nightLocalModePromptDate(): String = promptDate
        override fun setNightLocalModePromptDate(date: String): Boolean {
            promptDate = date
            return true
        }
    }
}

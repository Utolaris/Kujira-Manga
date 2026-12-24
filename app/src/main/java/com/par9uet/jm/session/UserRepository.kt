package com.par9uet.jm.session

import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.network.AuthAttemptOrigin
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.ActionResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.CommentPage
import com.par9uet.jm.core.model.UserProfile
import okhttp3.Cookie

/** Isolated authenticated session that can be promoted after the caller validates its generation. */
data class CandidateSession(
    val profile: UserProfile,
    val embeddedCookies: List<Cookie> = emptyList(),
    val jwtToken: String? = null,
)

/** Credential-bearing operations are reserved for the session coordinator. */
interface UserRepository : UserContentRepository {
    suspend fun login(username: String, password: String): NetWorkResult<CandidateSession>

    /**
     * 验证凭据但不改变活动会话，返回候选认证结果（含 cookie 快照）。
     *
     * @param origin 触发来源，只用于日志与登录密度统计。
     */
    suspend fun verifyLogin(
        username: String,
        password: String,
        origin: AuthAttemptOrigin = AuthAttemptOrigin.UNSPECIFIED,
    ): NetWorkResult<CandidateSession> =
        login(username, password)

    /** Read-only saved-cookie probe; the caller owns readiness and generation checks. */
    suspend fun probeActiveSession(): NetWorkResult<Unit>

    /**
     * 把已验证的候选会话提升为活动会话（持久化 cookie 并同步活动客户端）。
     * 调用方必须确认 session generation 仍然有效。
     *
     * @return true 仅当会话可被认定为「真的可用」（cookie 非空且写入成功）。
     */
    fun activateVerifiedSession(verified: CandidateSession, identity: com.par9uet.jm.core.model.User): Boolean

    /** Clears client-side session state without performing a network logout request. */
    fun clearSession()
}

/** Authenticated content operations available to presentation coordinators. */
interface UserContentRepository {
    suspend fun getHistoryComicList(): NetWorkResult<List<Comic>>
    suspend fun deleteHistoryComic(id: Int): NetWorkResult<Unit>
    suspend fun getHistoryCommentList(
        page: Int = 1,
        userId: Int
    ): NetWorkResult<CommentPage>

    suspend fun getSignData(
        userId: Int,
    ): NetWorkResult<SignInData>

    suspend fun signIn(
        userId: Int,
        dailyId: Int,
    ): NetWorkResult<ActionResult>
}

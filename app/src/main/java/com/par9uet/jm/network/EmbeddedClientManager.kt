package com.par9uet.jm.network


import com.google.gson.JsonParser
import com.par9uet.jm.core.network.AuthAttemptOrigin
import com.par9uet.jm.storage.CookieStorage
import com.par9uet.jm.utils.log
import com.par9uet.jm.utils.logError
import com.par9uet.jm.utils.redactSensitiveJson
import io.github.jukomu.jmcomic.api.enums.ClientType
import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.api.model.JmAlbum
import io.github.jukomu.jmcomic.api.model.JmUserInfo
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import io.github.jukomu.jmcomic.core.constant.JmConstants
import io.github.jukomu.jmcomic.core.config.JmConfiguration
import io.github.jukomu.jmcomic.core.net.OkHttpBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.Protocol
import okhttp3.Response
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 共享内置 API 客户端管理器。
 * 所有活动认证请求共享同一个 JmApiClient。登录本身在隔离 candidate client 上完成；
 * UserManager 通过 generation 校验后，才把完整认证 cookie 提升到活动客户端，避免登录
 * 网络阶段提前改写 A 的 shared client。这样 POST 请求仍能共享 AVS 会话，同时 transition
 * 期间不会把 shared client 悄悄切成另一个账号。
 *
 * 会话持久化不变量：
 * 1. CookieStorage 只保存“活动会话”的完整 cookie 快照（含 JMComic-Api-Java 登录时根据
 *    JSON 字段 "s" 构造的 AVS cookie），而不是响应 Set-Cookie 的子集。
 * 2. 活动客户端创建时通过 [JmApiClient.setCookies] 恢复会话；候选验证/隔离客户端
 *    （persistCookies = false）从不读写 CookieStorage。
 * 3. 所有可能改动存储/共享客户端的操作都带 session generation 守卫：
 *    clearSession() 使旧 generation 失效，迟到响应或陈旧候选结果无法恢复已清除的会话。
 * 4. 登录成功后的 cookie 提交由 UserManager 在会话锁内完成（activateCandidateSession），
 *    网络请求本身不持有该锁。
 *
 * SDK、候选登录和章节兜底共用设置中的 API 线路。
 */
class EmbeddedClientManager internal constructor(
    private val cookieStorage: CookieStorage,
    private val dohManager: com.par9uet.jm.network.DohManager,
    private val route: FixedApiRoute,
    /** 内置 API 请求的 `lang` 取值来源（用户设置，默认简体）。 */
    private val languageProvider: EmbeddedRequestLanguageProvider,
) {
    sealed class EmbeddedLoginResult {
        /**
         * @param sessionCookies 登录完成后从客户端自身 CookieJar 读取的完整认证 cookie
         * 状态。JMComic-Api-Java 在 login() 内部解析 JSON 字段 "s" 并构造 AVS
         * cookie 写入 CookieJar，因此该快照包含 AVS，而响应头 Set-Cookie 不包含。
         */
        data class Success(
            val userInfo: JmUserInfo,
            val sessionCookies: List<Cookie>,
            val jwtToken: String?,
        ) : EmbeddedLoginResult()

        data class Failure(
            val exception: ResponseException,
            val businessCode: Int?,
        ) : EmbeddedLoginResult()
    }

    private data class SharedClient(
        val client: JmApiClient,
        val contentClient: LanguageAwareJmApiClient,
        val clientSessionGeneration: Long,
    )

    @Volatile
    private var sharedClient: SharedClient? = null
    private val sharedSessionGeneration = AtomicLong(0L)
    private val readRevision = AtomicLong()
    // Chapter URLs depend on the authenticated session, not on comments or favorites.
    private val chapterRevision = AtomicLong()
    internal fun chapterScope() = chapterRevision.get() to currentLanguage()
    internal fun readScope() = readRevision.get() to currentLanguage()

    /** `/login` 尝试的滑动窗口时间戳，仅供 [recordLoginAttempt] 的密度观测，不参与业务判断。 */
    private val loginAttemptTimestamps = ArrayDeque<Long>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Process-owned: candidate clients share this executor and must not shut it down on close.
    // Idle workers expire so logging out leaves no permanent SDK worker threads behind.
    private val clientExecutor = EmbeddedTaskExecutor(
        ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
            threadFactory = java.util.concurrent.ThreadFactory { task ->
                Thread({
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    task.run()
                }, "jm-sdk-background")
            }
            allowCoreThreadTimeOut(true)
        },
        onFailure = { log("内置 API 后台初始化失败，可重试请求：${it.message}") },
    )

    fun getClient(): JmApiClient {
        return getSharedClient().client
    }

    fun getAlbum(id: String) = getSharedClient().contentClient.getAlbum(id)

    internal fun currentSessionGeneration(): Long = sharedSessionGeneration.get()

    internal fun currentLanguage(): String? = EmbeddedRequestLanguageScope.current(languageProvider)

    internal fun fetchComicRead(id: String, language: String?): JmAlbum? {
        val client = getClient()
        val languageProvider = EmbeddedRequestLanguageProvider { language }
        return EmbeddedRequestLanguageScope.withLanguage(languageProvider) {
            client.getComicRead(id)
        }.takeIf { it.images.isNotEmpty() }
    }

    private fun getSharedClient(): SharedClient {
        return sharedClient ?: synchronized(this) {
            sharedClient ?: run {
                val sessionGeneration = sharedSessionGeneration.get()
                val loginBusinessCode = ThreadLocal<Int?>()
                val created = createClient(
                    persistCookies = true,
                    loginBusinessCode = loginBusinessCode,
                    clientSessionGeneration = sessionGeneration,
                )
                SharedClient(
                    client = created.client,
                    contentClient = created,
                    clientSessionGeneration = sessionGeneration,
                ).also { sharedClient = it }
            }
        }
    }

    /**
     * 候选会话验证：在隔离客户端上验证凭据。成功后返回候选会话的完整 cookie 快照
     * （含 AVS）。候选客户端不读写 CookieStorage、不影响共享客户端，验证完成后即关闭；
     * 是否提升为活动会话由 UserManager 按 generation 决定。
     *
     * @param origin 只用于日志与计数；拒绝原因需结合请求密度和错误上下文判断。
     */
    fun verifyCandidate(
        username: String,
        password: String,
        origin: AuthAttemptOrigin = AuthAttemptOrigin.UNSPECIFIED,
    ): EmbeddedLoginResult {
        val loginUrl = route.endpoint
        val loginBusinessCode = ThreadLocal<Int?>()
        val loginJwtToken = ThreadLocal<String?>()
        loginBusinessCode.set(null)
        val candidate = createClient(
            persistCookies = false,
            loginBusinessCode = loginBusinessCode,
            loginJwtToken = loginJwtToken,
            clientSessionGeneration = null,
        ).client
        val attempt = recordLoginAttempt(origin)
        return try {
            // Preserve backend affinity without sharing the active authentication token.
            candidate.setCookies(cookieStorage.getOrNull().orEmpty().filter {
                it.name == "__cflb" && it.expiresAt > System.currentTimeMillis() && it.matches(loginUrl)
            })
            val userInfo = candidate.login(username, password)
            val sessionCookies = candidate.getCookies()
            val cookieNames = sessionCookies.map { it.name }
            log(
                "Login",
                "verifyCandidate SUCCESS origin=$origin attempt=$attempt " +
                    "uid=${userInfo.uid} username=${userInfo.username} " +
                    "cookieCount=${sessionCookies.size} cookieNames=$cookieNames",
            )
            if (sessionCookies.isEmpty()) {
                logError("Login", "verifyCandidate: SDK login returned empty cookies — not a usable session")
            }
            EmbeddedLoginResult.Success(userInfo, sessionCookies, loginJwtToken.get())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            logError(
                "Login",
                "verifyCandidate FAILURE origin=$origin attempt=$attempt " +
                    "businessCode=${loginBusinessCode.get()} " +
                    "httpCode=${e.errorCode} message=${e.message}",
            )
            EmbeddedLoginResult.Failure(e, loginBusinessCode.get())
        } finally {
            loginBusinessCode.remove()
            loginJwtToken.remove()
            closeAsync(candidate)
        }
    }

    /** Observe login density without inferring a server-side risk-control policy. */
    private fun recordLoginAttempt(origin: AuthAttemptOrigin): Int {
        val now = System.currentTimeMillis()
        val count = synchronized(loginAttemptTimestamps) {
            loginAttemptTimestamps.addLast(now)
            while (loginAttemptTimestamps.isNotEmpty() &&
                now - loginAttemptTimestamps.first() > LOGIN_ATTEMPT_WINDOW_MS
            ) {
                loginAttemptTimestamps.removeFirst()
            }
            loginAttemptTimestamps.size
        }
        val windowSeconds = LOGIN_ATTEMPT_WINDOW_MS / 1_000
        log("Login", "login attempt origin=$origin windowCount=$count/${windowSeconds}s")
        if (count >= LOGIN_ATTEMPT_BURST_THRESHOLD) {
            logError(
                "Login",
                "登录请求过于密集：${windowSeconds}s 内第 $count 次（本次 origin=$origin）。" +
                    "服务端可能把自动重登软拒绝成「無效的用戶名和/或密碼」，" +
                    "该报文与「凭据真的失效」在 code 上无法区分。",
            )
        }
        return count
    }

    /**
     * 把验证通过的候选会话提升为活动会话：持久化完整 cookie（含 AVS），并同步到已存在的
     * 共享客户端 CookieJar。
     *
     * **故意不把 username 写进共享客户端内存缓存。** JMComic-Api-Java 在 cookie 失效后会用
     * `login(username, decryptPasswordFromMemory())` 自动重登；共享客户端从不持有密码，
     * 一旦写入 username 就会在 `FormBody.Builder.add` 上 NPE（“Parameter specified as non-null”）。
     * 401 应由 [com.par9uet.jm.session.UserManager] 用本地保存的密码走恢复登录。
     * 评论成功后的 username 映射由 [AuthenticatedEmbeddedClient] 的 ParseResponseException 兜底。
     *
     * 调用方（UserManager）必须在持有会话锁、且确认用户 session generation 仍然有效之后
     * 调用；本方法内部再用内置会话 generation 做第二道守卫。
     *
     * @param username 仅用于日志核对，不写入 SDK 客户端。
     */
    fun activateCandidateSession(cookies: List<Cookie>, jwtToken: String?, username: String?, identity: com.par9uet.jm.core.model.User): Boolean {
        val cookieNames = cookies.map { it.name }
        log(
            "Login",
            "activateCandidateSession cookieCount=${cookies.size} names=$cookieNames username=$username",
        )
        if (cookies.isEmpty()) {
            logError("Login", "activateCandidateSession: empty cookie snapshot, refuse promote")
            return false
        }
        val persistenceGeneration = sharedSessionGeneration.get()
        return synchronized(this) {
            runCatching {
                if (!isCurrentSession(persistenceGeneration)) return false
                val previous = cookieStorage.getOrNull() ?: return false
                val shared = getSharedClient()
                if (!isCurrentSession(shared.clientSessionGeneration)) {
                    logError(
                        "Login",
                        "activateCandidateSession: shared client generation stale " +
                            "(${shared.clientSessionGeneration} vs $persistenceGeneration)",
                    )
                    return false
                }
                try {
                    shared.client.setCookies(cookies)
                    if (!cookieStorage.setAuthenticatedSession(cookies, jwtToken, identity)) {
                        shared.client.setCookies(previous)
                        logError("Login", "activateCandidateSession: storage failed; retained previous cookies")
                        return false
                    }
                } catch (error: Exception) {
                    shared.client.setCookies(previous)
                    throw error
                }
                chapterRevision.incrementAndGet()
                readRevision.incrementAndGet()
                // 不写 cacheUsername：见方法注释（FormBody null / SDK 自动重登）。
                log("Login", "activateCandidateSession: shared client cookies applied ok")
                true
            }.getOrElse { error ->
                logError("Login", "activateCandidateSession: apply cookies failed: ${error.message}")
                false
            }
        }
    }

    /**
     * 清除内存中的内置 API 会话（不发送登出请求）。断开客户端也会丢弃 JMComic 私有的
     * username/加密密码缓存，并让旧 generation 失效，之后的迟到响应无法再写入存储。
     */
    fun clearSession() {
        val staleClient = synchronized(this) {
            sharedSessionGeneration.incrementAndGet()
            chapterRevision.incrementAndGet()
            readRevision.incrementAndGet()
            sharedClient?.also { sharedClient = null }
        }
        staleClient?.client?.setCookies(emptyList())
        staleClient?.client?.let(::closeAsync)
    }

    private fun createClient(
        persistCookies: Boolean,
        loginBusinessCode: ThreadLocal<Int?>,
        loginJwtToken: ThreadLocal<String?>? = null,
        clientSessionGeneration: Long?,
    ): LanguageAwareJmApiClient {
        val config = JmConfiguration.Builder()
            .clientType(ClientType.API)
            .executor(clientExecutor)
            .timeout(Duration.ofSeconds(15))
            // 禁用 SDK 不区分 HTTP 方法的通用重试（避免重放收藏切换、评论、签到等非幂等 POST 写操作）；
            // 仅由下方 IdempotentReadRetryInterceptor 对幂等读请求（GET/HEAD）执行最多 1 次重试。
            .retryTimes(0)
            .apiDomains(JmConstants.DEFAULT_API_DOMAINS)
            .imageTimeout(Duration.ofSeconds(60))
            .downloadThreadPoolSize(2)
            .build()
        val context = OkHttpBuilder.build(config)
        val domainManager = context.domainManager
        val clientWithCookieInjection = context.client.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .dns(dohManager)
            .fixedApiRoute(route)
            .addInterceptor(EmbeddedRequestControlScope)
            .apply { if (persistCookies) addInterceptor(IdempotentReadRetryInterceptor()) }
            .addInterceptor(apiTraffic)
            .addInterceptor { chain ->
                val incoming = chain.request()
                val trustedDomains = setOf(incoming.url.host)
                // SDK 2.x signs and decodes each request with its own timestamp.
                val request = incoming.withEmbeddedLang(trustedDomains, currentLanguage())
                val response = chain.proceed(request)
                if (request.method !in listOf("GET", "HEAD")) readRevision.incrementAndGet()
                response
            }
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // Business-code inspection must run after BridgeInterceptor decompresses JSON.
                captureLoginBusinessCode(response.request, response, loginBusinessCode, loginJwtToken)
                response
            }
            .addNetworkInterceptor { chain ->
                // Only the resolved endpoint can receive credentials. Redirects are disabled.
                val original = chain.request()
                val trustedAuthDomains = setOf(route.endpoint.host)
                if (!original.url.isHttps || original.url.host !in trustedAuthDomains) {
                    throw java.io.IOException("API 线路已更改，请重试")
                }
                var sentCookieNames: List<String> = emptyList()
                val request = if (persistCookies) {
                    // getOrNull()==null（Keystore 暂不可读）时不注入也不合并写回。
                    val allowed = if (isCurrentSession(clientSessionGeneration)) {
                        embeddedCookiesForRequest(
                            cookieStorage.getOrNull().orEmpty(),
                            original.url,
                            trustedAuthDomains,
                        )
                    } else emptyList()
                    sentCookieNames = allowed.map { it.name }
                    val jwt = if (isCurrentSession(clientSessionGeneration)) cookieStorage.bearerToken() else null
                    original.withEmbeddedAuthHeaders(allowed, jwt, trustedAuthDomains)
                } else original
                val response = chain.proceed(request)
                if (response.code == 401) {
                    // 晚间「登录成功但几秒后又 401」的排查里，最缺的就是这两项证据：
                    // 请求究竟打到了哪个 host，以及当时实际带上了哪些 cookie 名。
                    // 只有 cookie 名，没有值 —— 不要在这里泄露会话材料。
                    logError(
                        "AuthEmbedded",
                        "401 host=${request.url.host} path=${request.url.encodedPath} " +
                            "sentCookies=$sentCookieNames",
                    )
                }
                if (persistCookies && clientSessionGeneration != null &&
                    request.url.host == route.endpoint.host
                ) {
                    synchronized(this) {
                        if (isCurrentSession(clientSessionGeneration)) {
                            // mergeEmbeddedResponseCookies：响应可以更新 theme/__cflb/ipm5 这类
                            // 非会话 cookie，但**不能**改写或新增会话令牌 AVS。
                            // 原实现只判「打在可信域」，不判请求是否需要会话，等于让任意公开响应
                            // 都能污染持久化会话快照；而请求侧在同名 AVS 之间按顺序取第一个，
                            // 选到旧值就表现为「登录成功却持续 401」。
                            persistEmbeddedResponseCookies(
                                cookieStorage,
                                Cookie.parseAll(request.url, response.headers),
                            )
                        }
                    }
                }
                // BridgeInterceptor saves headers into the candidate jar after this returns.
                // Only SDK login's decoded JSON field s may create AVS.
                if (persistCookies) response else response.newBuilder()
                    .headers(response.headers.withoutEmbeddedSessionCookie())
                    .build()
            }
            .build()
        val jmClient = JmApiClient(config, clientWithCookieInjection, context.cookieManager, domainManager)
        if (persistCookies) {
            // 会话恢复由 UserManager 统一调度，禁用 SDK 隐式自动重登/续登绑定。
            jmClient.requireSessionRecoveryBinding()
        }
        if (persistCookies && isCurrentSession(clientSessionGeneration)) {
            // 活动客户端创建时恢复完整持久化会话（含 AVS），进程重启后收藏等认证请求
            // 无需等待网络验证即可使用已恢复的会话。
            restoreSessionIntoClient(jmClient)
        }

        return LanguageAwareJmApiClient(jmClient, config.cachePool, languageProvider)
    }

    private fun restoreSessionIntoClient(client: JmApiClient) {
        // null = Keystore 暂不可读，跳过恢复；不可当成空会话写入。
        val storedCookies = cookieStorage.getOrNull() ?: return
        if (storedCookies.isEmpty()) return
        runCatching { client.setCookies(storedCookies) }
            .onFailure { log("EmbeddedClientManager: 恢复内置 API 会话失败：" + it.message) }
    }

    private fun isCurrentSession(clientSessionGeneration: Long?): Boolean {
        return clientSessionGeneration != null &&
            sharedSessionGeneration.get() == clientSessionGeneration
    }

    private fun closeAsync(client: JmApiClient) {
        cleanupScope.launch {
            try {
                client.close()
            } catch (e: Exception) {
                log("关闭内置 API 客户端失败：" + e.message)
            }
        }
    }

    /**
     * JmApiResponse validates the JSON business code, while ResponseException.errorCode is built
     * from the HTTP status. Capture the former before the library consumes the response body.
     * JmApiClient.login() is synchronous, so the ThreadLocal associates the code with this login
     * call even when another login is using the shared client concurrently.
     */
    private fun captureLoginBusinessCode(
        request: okhttp3.Request,
        response: okhttp3.Response,
        businessCode: ThreadLocal<Int?>,
        loginJwtToken: ThreadLocal<String?>?,
    ) {
        if (request.url.pathSegments.lastOrNull() != "login") return
        try {
            val encoding = response.header("Content-Encoding").orEmpty()
            val contentType = response.header("Content-Type").orEmpty()
            val rawPeek = response.peekBody(LOGIN_RESPONSE_PEEK_BYTES).bytes()
            val text = decodeLoginBodyForLog(rawPeek, encoding)
            log(
                "Login",
                "login HTTP=${response.code} url=${request.url.encodedPath} " +
                    "contentEncoding=$encoding contentType=$contentType " +
                    "peekBytes=${rawPeek.size} body=${redactSensitiveJson(text)}",
            )
            val jsonCandidate = text.trim()
            if (jsonCandidate.startsWith("{") || jsonCandidate.startsWith("[")) {
                val json = JsonParser.parseString(jsonCandidate).asJsonObject
                val code = json.get("code")?.takeUnless { it.isJsonNull }?.asInt
                businessCode.set(code)
                loginJwtToken?.set(officialLoginJwt(json, request.header("Tokenparam")))
                log("Login", "login businessCode=$code")
            } else {
                logError("Login", "login response is not JSON after decode; businessCode not captured")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            logError("Login", "login response parse/log failed: ${error.message}")
        }
    }

    /**
     * OkHttp 应用层拦截器看到的 body 仍可能是 gzip（业务解压在更内层 / peek 不触发透明解压）。
     * 日志侧自行识别 magic 并 gunzip，保证导出日志里能看到可读 JSON。
     */
    private fun decodeLoginBodyForLog(raw: ByteArray, contentEncoding: String): String {
        fun isGzip(bytes: ByteArray) =
            bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

        val gunzipped = if (isGzip(raw) || contentEncoding.contains("gzip", ignoreCase = true)) {
            runCatching {
                java.util.zip.GZIPInputStream(raw.inputStream()).use { it.readBytes() }
            }.getOrElse { raw }
        } else {
            raw
        }
        return runCatching { String(gunzipped, Charsets.UTF_8) }.getOrElse {
            "non-utf8 bytes=${gunzipped.size} headHex=${gunzipped.take(32).joinToString(" ") { b -> "%02x".format(b) }}"
        }
    }

    internal companion object {
        private const val LOGIN_RESPONSE_PEEK_BYTES = 256L * 1024L

        /** Diagnostic window only; recovery uses its own 30s–300s cooldown. */
        private const val LOGIN_ATTEMPT_WINDOW_MS = 300_000L
        private const val LOGIN_ATTEMPT_BURST_THRESHOLD = 3
    }
}

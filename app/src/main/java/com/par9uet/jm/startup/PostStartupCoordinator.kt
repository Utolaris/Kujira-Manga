package com.par9uet.jm.startup

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.concurrent.ForegroundWork
import com.par9uet.jm.core.model.ConnectionModeStatus
import com.par9uet.jm.network.DohManager
import com.par9uet.jm.session.UserManager
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.utils.log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import com.par9uet.jm.session.UserSessionSnapshot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.CoroutineContext

/** Coordinates work that improves later interactions without delaying the first safe screen. */
class PostStartupCoordinator(
    private val scope: CoroutineScope,
    private val workContext: CoroutineContext,
    private val foregroundWork: ForegroundWork,
    private val doh: Lazy<DohManager>,
    private val settings: Lazy<LocalSettingManager>,
    private val user: Lazy<UserManager>,
    private val mode: Lazy<ConnectionModeStatus>,
    private val toastManager: ToastManager,
    private val refreshConfig: suspend () -> Unit,
    private val loadSearchHistory: suspend () -> Unit,
    private val loadReadHistory: suspend () -> Unit,
    private val loadLocalHistory: () -> Unit,
    private val installChannels: () -> Unit,
    private val home: StartupHomeLoad,
    private val awaitFavorites: suspend () -> Unit,
    private val checkUpdates: suspend () -> Unit,
    private val checkCache: suspend () -> Unit,
    private val checkUnread: suspend () -> Unit,
) {
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        // 手动登录独立于冷启动网络任务；本地模式下等待切回在线，同一代只消费一次。
        scope.launch(workContext) {
            combine(user.value.manualLogin, mode.value.isLocalModeFlow) { session, local ->
                session.takeUnless { local || mode.value.isLocalMode }
            }.filterNotNull().distinctUntilChanged().collect { session ->
                task("登录签到") { checkSignIn(session, newLogin = true) }
            }
        }
        scope.launch(workContext) {
            runStartupPhases(
                authenticated = {
                    // DoH、远端配置与只读探活/自动签到；不含收藏同步，收藏同步只在进入收藏页时触发。
                    task("会话与远端配置") {
                        runAuthenticatedStartupTasks(
                            initDoh = { doh.value.init() },
                            refreshRemoteConfig = { task("图源配置", refreshConfig) },
                            verifyUser = { task("会话恢复", ::restoreAccount) },
                        )
                    }
                },
                local = {
                    // Local restoration shares one lane and yields whenever cached-home covers
                    // or scrolling are active so cold-start fling stays free of disk/IPC contention.
                    yieldIfBusyTask("搜索历史", loadSearchHistory)
                    yieldIfBusyTask("阅读历史", loadReadHistory)
                    yieldIfBusyTask("本地浏览历史") { loadLocalHistory() }
                    yieldIfBusyTask("桌面图标入口") { settings.value.applyLauncherDisguiseIfNeeded() }
                    yieldIfBusyTask("通知渠道") { installChannels() }
                },
                awaitContent = {
                    home.awaitIdle()
                    // 恰好在这时用户已进入收藏页的同步仍算首屏工作；冷启动本身不发起同步。
                    awaitFavorites()
                },
                maintenance = {
                    // 解析器探测、更新检查与缓存扫描都排在首屏内容之后，不与首批浏览争抢网络/磁盘。
                    // 先等待一次完整静默窗口，后续任务若前台再度忙碌（如用户再次滑动）则立即避让。
                    foregroundWork.awaitIdle()
                    yieldIfBusyTask("DoH 自动选线") { doh.value.autoSelectFastest() }
                    yieldIfBusyTask("自动检查更新", checkUpdates)
                    yieldIfBusyTask("缓存额度检查", checkCache)
                },
                unread = {
                    idleTask("未读通知检查", checkUnread)
                },
            )
        }
    }

    private suspend fun restoreAccount() {
        val manager = user.value
        val cold = manager.currentSessionSnapshot()
        if (!mode.value.isLocalMode && manager.manualLogin.value == null) {
            manager.verifyStoredLogin()
            if (cold.accountId > 0 && manager.currentSessionSnapshot() == cold) {
                task("冷启动签到") {
                    withTimeoutOrNull(3_000L) { foregroundWork.awaitIdleIfBusy() }
                    checkSignIn(cold, newLogin = false)
                }
            }
        }
    }

    private suspend fun checkSignIn(session: UserSessionSnapshot, newLogin: Boolean) {
        if (mode.value.isLocalMode || user.value.currentSessionSnapshot() != session) return
        val preferences = settings.value
        user.value.autoSignInIfNeeded(
            enabled = newLogin || preferences.currentAutoSignInEnabled(),
            expectedSession = session,
            toastManager = toastManager,
            alreadySignedToday = { accountId, today -> !newLogin && preferences.lastAutoSignInDate(accountId) == today },
            onSignedToday = { accountId, today -> preferences.markAutoSignInDate(accountId, today) },
        )
    }

    private suspend fun yieldIfBusyTask(name: String, block: suspend () -> Unit) {
        foregroundWork.awaitIdleIfBusy()
        task(name, block)
    }

    private suspend fun idleTask(name: String, block: suspend () -> Unit) {
        foregroundWork.awaitIdle()
        task(name, block)
    }

    private suspend fun task(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log("启动后任务", "$name 失败：${error.message}")
        }
    }
}

/** Activates DoH before remote configuration and account verification start in parallel. */
internal suspend fun runAuthenticatedStartupTasks(
    initDoh: suspend () -> Unit,
    refreshRemoteConfig: suspend () -> Unit,
    verifyUser: suspend () -> Unit,
) {
    initDoh()
    supervisorScope {
        launch { refreshRemoteConfig() }
        launch { verifyUser() }
    }
}

/**
 * 认证/本地恢复/首页内容三条路径并行；维护与未读通知按固定顺序收尾。
 *
 * 维护阶段实际等的是「认证 + 首页首批内容 + 本地恢复」三者都结束：认证在这里显式 join，
 * 首页内容经 [awaitContent]、本地恢复经下面的 join 挡住。不要只依赖其中一处，
 * 否则某一阶段抛 CancellationException 或调整顺序后，磁盘维护就会和首屏抢资源。
 */
internal suspend fun runStartupPhases(
    authenticated: suspend () -> Unit,
    local: suspend () -> Unit,
    awaitContent: suspend () -> Unit,
    maintenance: suspend () -> Unit,
    unread: suspend () -> Unit,
) = coroutineScope {
    val authentication = launch { authenticated() }
    val restoration = launch { local() }
    authentication.join()
    awaitContent()
    restoration.join()
    maintenance()
    unread()
}

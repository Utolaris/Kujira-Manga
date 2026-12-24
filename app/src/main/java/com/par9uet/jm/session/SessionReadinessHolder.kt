package com.par9uet.jm.session
import com.par9uet.jm.core.network.AuthenticatedSessionRequiredException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** [UserManager] 与仓库层共享的会话就绪状态容器，避免仓库反向依赖 UserManager。 */
class SessionReadinessHolder {
    @Volatile
    internal var requestExecutor: AuthenticatedRequestExecutor? = null

    private val _state = MutableStateFlow(SessionReadiness.Unknown)
    val state: StateFlow<SessionReadiness> = _state.asStateFlow()

    fun set(value: SessionReadiness) {
        _state.value = value
    }
}

/**
 * Wait until session restoration reaches a terminal authentication state. Authenticated work
 * must never fall through merely because restoration is taking longer than an arbitrary timeout.
 */
suspend fun SessionReadinessHolder.awaitReady(): SessionReadiness {
    val current = state.value
    if (current == SessionReadiness.Authenticated || current == SessionReadiness.Unauthenticated) {
        return current
    }
    return state.first {
        it == SessionReadiness.Authenticated || it == SessionReadiness.Unauthenticated
    }
}

/** Shared ordering gate for every authenticated Embedded request. */
class AuthenticatedSessionGate(
    private val readinessHolder: SessionReadinessHolder,
) {
    suspend fun <T> run(block: suspend () -> T): T {
        val executor = readinessHolder.requestExecutor
        if (executor != null && coroutineContext[BoundAuthenticatedRequest.Key] == null) {
            // Capture the identity before waiting, so a login during restoration cannot make
            // an old account's request start against the new client's cookies.
            return executor.execute(block)
        }
        if (readinessHolder.awaitReady() != SessionReadiness.Authenticated) {
            throw AuthenticatedSessionRequiredException()
        }
        coroutineContext.ensureActive()
        val result = block()
        coroutineContext.ensureActive()
        return result
    }
}

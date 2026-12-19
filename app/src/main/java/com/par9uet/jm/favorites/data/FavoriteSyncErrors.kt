package com.par9uet.jm.favorites.data

import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.NetworkErrorKind
import com.par9uet.jm.core.network.AuthenticatedSessionRequiredException
import com.par9uet.jm.core.network.isFormBodyNullParameter
import com.par9uet.jm.core.SessionRecoveryException
import com.par9uet.jm.core.network.TrafficPaused
import io.github.jukomu.jmcomic.api.exception.NetworkException
import io.github.jukomu.jmcomic.api.exception.ParseResponseException
import io.github.jukomu.jmcomic.api.exception.ResponseException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** 把异常链压成一行，供日志与用户可见文案使用，避免只剩「登录失效」。 */
internal fun Throwable.causeChainText(maxDepth: Int = 8): String {
    return generateSequence(this) { it.cause }
        .take(maxDepth)
        .joinToString(" <- ") { t ->
            val msg = t.message?.replace('\n', ' ')?.take(160).orEmpty()
            "${t.javaClass.simpleName}:$msg"
        }
}

internal fun Throwable.isFavoriteRateLimit(): Boolean =
    generateSequence(this) { it.cause }.take(16).any {
        it is TrafficPaused || (it is ResponseException && (it.errorCode == 403 || it.errorCode == 429))
    }

/** Classify before the sync boundary loses the SDK exception and its nested cause. */
internal fun Throwable.toFavoriteSyncError(): NetWorkResult.Error {
    val causes = generateSequence(this) { it.cause }.take(16).toList()
    causes.filterIsInstance<CancellationException>().firstOrNull()?.let { throw it }
    // Preserve cooldown errors before a nested original 401 can reclassify them as logout.
    causes.filterIsInstance<SessionRecoveryException>().firstOrNull()?.let { return it.error }
    causes.filterIsInstance<TrafficPaused>().firstOrNull()?.let {
        return NetWorkResult.Error(it.message.orEmpty(), kind = NetworkErrorKind.Network, cause = it)
    }
    val response = causes.filterIsInstance<ResponseException>().firstOrNull()
    val authException = causes.filterIsInstance<AuthenticatedSessionRequiredException>().firstOrNull()
    val formBodyNull = isFormBodyNullParameter()
    val chain = causeChainText()
    // 本地模式拦截不是登录失效：不得再报「登录已失效」。
    val localModeBlocked = causes.any { it is com.par9uet.jm.core.network.LocalModeUnavailableException }
    val kind = when {
        localModeBlocked -> NetworkErrorKind.Unknown
        authException != null || response?.errorCode == 401 ->
            NetworkErrorKind.Authentication
        causes.any { it is ParseResponseException } -> NetworkErrorKind.Parsing
        response != null -> NetworkErrorKind.Server
        causes.any { it is NetworkException || it is IOException } -> NetworkErrorKind.Network
        else -> NetworkErrorKind.Unknown
    }
    val message = when {
        localModeBlocked -> com.par9uet.jm.core.model.LOCAL_MODE_UNAVAILABLE_MESSAGE
        kind == NetworkErrorKind.Network -> {
            val detail = causes.firstOrNull { it is NetworkException || it is IOException }
                ?.message?.replace('\n', ' ')?.take(120).orEmpty()
            buildString {
                append("网络连接失败，请检查网络后重试")
                if (detail.isNotBlank()) append("：").append(detail)
            }
        }
        kind == NetworkErrorKind.Authentication -> {
            val detail = when {
                authException != null -> authException.message?.replace('\n', ' ')?.take(160)
                    ?: chain.take(160)
                response != null -> "HTTP ${response.errorCode} ${response.message?.take(120).orEmpty()}"
                else -> chain.take(160)
            }
            buildString {
                append("登录已失效，请重新登录后同步")
                if (detail.isNotBlank()) append("：").append(detail)
            }
        }
        kind == NetworkErrorKind.Server -> {
            val status = response?.errorCode?.takeIf { it > 0 }?.toString().orEmpty()
            val serverMsg = response?.message?.replace('\n', ' ')?.take(120).orEmpty()
            buildString {
                append("收藏同步被服务器拒绝")
                if (status.isNotBlank()) append("（HTTP ").append(status).append("）")
                if (serverMsg.isNotBlank()) append("：").append(serverMsg)
                if (serverMsg.isBlank() && status.isBlank()) append("，请稍后重试")
            }
        }
        kind == NetworkErrorKind.Parsing -> {
            val parseMsg = causes.firstOrNull { it is ParseResponseException }
                ?.message?.replace('\n', ' ')?.take(120).orEmpty()
            buildString {
                append("收藏同步响应解析失败，请稍后重试或更新应用")
                if (parseMsg.isNotBlank()) append("：").append(parseMsg)
            }
        }
        else -> {
            val msg = this.message?.replace('\n', ' ')?.take(200)
            if (formBodyNull) "请求构造失败，已保留登录状态，请稍后重试"
            else if (!msg.isNullOrBlank()) "收藏同步失败：$msg" else "收藏同步失败，请重试（$chain）"
        }
    }
    return NetWorkResult.Error(
        message = message,
        code = response?.errorCode ?: -1,
        kind = kind,
        cause = this,
    )
}

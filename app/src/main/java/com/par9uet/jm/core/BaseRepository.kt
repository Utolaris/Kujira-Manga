package com.par9uet.jm.core
import retrofit2.HttpException
import com.par9uet.jm.core.network.trafficPause
import com.par9uet.jm.core.network.AuthFailure
import com.par9uet.jm.core.network.AuthenticatedSessionRequiredException
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.NetworkErrorKind
import com.par9uet.jm.core.network.ResponseWrapper
import com.par9uet.jm.utils.logError
import com.par9uet.jm.core.SessionRecoveryException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import com.par9uet.jm.core.concurrent.backgroundIoDispatcher
import kotlinx.coroutines.withContext

open class BaseRepository {

    suspend fun <T> safeApiCall(apiCall: suspend () -> ResponseWrapper<T>): NetWorkResult<T> {
        return try {
            val response = apiCall()
            if (response.code == 200) {
                response.data?.let { NetWorkResult.Success(it) }
                    ?: NetWorkResult.Error("响应数据为空")
            } else {
                val errMsg = response.errorMsg ?: "未知错误"
                logError(this::class.java.simpleName, "API 返回错误: $errMsg")
                // 透传服务端错误码，供上层区分凭据失效（401）与临时网络错误
                NetWorkResult.Error(errMsg, response.code)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleException(e)
        }
    }

    protected suspend inline fun <T> safeEmbeddedCall(
        operation: String,
        crossinline block: suspend () -> T,
    ): NetWorkResult<T> = withContext(backgroundIoDispatcher()) {
        try {
            NetWorkResult.Success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: SessionRecoveryException) {
            error.error
        } catch (error: com.par9uet.jm.core.network.LocalModeUnavailableException) {
            return@withContext NetWorkResult.Error(
                message = com.par9uet.jm.core.model.LOCAL_MODE_UNAVAILABLE_MESSAGE,
                kind = NetworkErrorKind.Unknown,
                cause = error,
            )
        } catch (error: AuthenticatedSessionRequiredException) {
            // 没有可用会话：这是「需要登录」，不是网络故障。必须带上 Authentication，
            // 否则上层（如收藏弹窗按 errorKind == Authentication 判断）只会显示成普通错误，
            // 用户拿不到登录引导。
            NetWorkResult.Error(
                message = error.message ?: "请先登录",
                kind = NetworkErrorKind.Authentication,
                cause = error,
            )
        } catch (error: Exception) {
            error.trafficPause()?.let {
                return@withContext NetWorkResult.Error(it.message.orEmpty(), kind = NetworkErrorKind.Network, cause = it)
            }
            logError(this@BaseRepository::class.java.simpleName, "$operation: ${error.message}")
            NetWorkResult.Error("$operation：${error.message ?: "未知错误"}")
        }
    }

    private fun handleException(e: Exception): NetWorkResult.Error {
        e.trafficPause()?.let {
            return NetWorkResult.Error(it.message.orEmpty(), kind = NetworkErrorKind.Network, cause = it)
        }
        logError(this::class.java.simpleName, "请求异常: ${e.stackTraceToString()}")
        return when (e) {
            is SocketTimeoutException -> NetWorkResult.Error(
                "网络连接超时",
                authFailure = AuthFailure.TemporaryFailure,
            )
            is ConnectException -> NetWorkResult.Error(
                "网络连接失败",
                authFailure = AuthFailure.TemporaryFailure,
            )
            is UnknownHostException -> NetWorkResult.Error(
                "网络不可用",
                authFailure = AuthFailure.TemporaryFailure,
            )
            is IOException -> NetWorkResult.Error(
                "网络请求失败",
                authFailure = AuthFailure.TemporaryFailure,
            )
            is HttpException -> {
                NetWorkResult.Error("网络错误：${e.code()}", e.code())
            }

            else -> NetWorkResult.Error(
                e.message ?: "未知错误"
            )
        }
    }
}

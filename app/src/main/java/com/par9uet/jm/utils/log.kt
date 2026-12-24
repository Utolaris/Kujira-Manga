package com.par9uet.jm.utils

import android.util.Log

inline fun <reified T> T.log(msg: String) = log(T::class.java.simpleName, msg)

fun log(tag: String, msg: String) {
    try {
        Log.d("[KUJIRA-MANGA] $tag", msg)
        LogBuffer.append(tag, msg)
    } catch (e: Throwable) {
        try { Log.e("[KUJIRA-MANGA] $tag", "LogBuffer.append failed: ${e.message}") } catch (_: Throwable) {}
    }
}

fun logError(tag: String, msg: String) {
    try {
        Log.e("[KUJIRA-MANGA] $tag", msg)
        LogBuffer.appendError(tag, msg)
    } catch (e: Throwable) {
        try { Log.e("[KUJIRA-MANGA] $tag", "LogBuffer.appendError failed: ${e.message}") } catch (_: Throwable) {}
    }
}

/** 把异常链压成一行，供日志与用户可见文案使用，避免只剩「登录失效」。 */
internal fun Throwable.causeChainText(maxDepth: Int = 8): String {
    return generateSequence(this) { it.cause }
        .take(maxDepth)
        .joinToString(" <- ") { t ->
            val msg = t.message?.replace('\n', ' ')?.take(160).orEmpty()
            "${t.javaClass.simpleName}:$msg"
        }
}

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

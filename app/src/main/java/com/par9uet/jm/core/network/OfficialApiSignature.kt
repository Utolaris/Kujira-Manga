package com.par9uet.jm.core.network

import com.par9uet.jm.utils.md5

/** JMComic3 v2.1.15 `HttpUtil` token headers. Keep the timestamp used by response decoding. */
object OfficialApiSignature {
    const val VERSION = "2.1.15"
    const val SECRET = "185Hcomic3PAPP7R"
    const val FALLBACK_SECRET = "18comicAPPContent"

    /** Matches JMComic3 module 3450: computed once when the process loads. */
    val processTimestamp: String = (System.currentTimeMillis() / 1000).toString()

    internal val responseSecrets = listOf(SECRET, FALLBACK_SECRET)

    fun token(timestamp: String): String = md5(timestamp + "18comicAPP")
    internal fun responseKeys(timestamp: String): List<String> =
        responseSecrets.map { secret -> md5(timestamp + secret) }

    fun tokenParam(timestamp: String): String = "$timestamp,$VERSION"
}

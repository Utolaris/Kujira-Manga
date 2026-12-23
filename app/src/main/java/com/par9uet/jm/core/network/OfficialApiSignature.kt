package com.par9uet.jm.core.network

import com.par9uet.jm.utils.md5

/** JMComic3 v2.1.14 `HttpUtil` token headers. Keep the timestamp used by response decoding. */
object OfficialApiSignature {
    const val VERSION = "2.1.14"
    const val SECRET = "185Hcomic3PAPP7R"
    const val FALLBACK_SECRET = "18comicAPPContent"
    const val HEADER_X_REQUESTED_WITH = "X-Requested-With"
    const val REQUESTED_WITH = "com.a7m3p9xv.t6qk2z8.app"

    /** Matches JMComic3 v2.1.14 module 3450: computed once when the process loads. */
    val processTimestamp: String = (System.currentTimeMillis() / 1000).toString()

    internal val responseSecrets = listOf(SECRET, FALLBACK_SECRET)

    fun token(timestamp: String): String = md5(timestamp + SECRET)
    internal fun responseKeys(timestamp: String): List<String> =
        responseSecrets.map { secret -> md5(timestamp + secret) }

    fun tokenParam(timestamp: String): String = "$timestamp,$VERSION"
}

package com.par9uet.jm.network

import com.par9uet.jm.core.network.OfficialApiSignature
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.Request

/** Align SDK API headers and form posts with the official WebView client. */
internal fun Request.withOfficialApiRequest(apiDomains: Collection<String>): Request {
    if (!url.isHttps || url.host !in apiDomains) return this
    val timestamp = header("tokenparam")?.substringBefore(',')?.takeIf { it.isNotEmpty() }
        ?: return this
    val builder = newBuilder()
        .header("Tokenparam", OfficialApiSignature.tokenParam(timestamp))
        .header("Token", OfficialApiSignature.token(timestamp))

    // SDK response decryption uses this same timestamp, so retain it while replacing its
    // older token secret/version. Official fetchPost sends FormData for these API calls.
    val form = body as? FormBody
    if (method == "POST" && form != null && url.encodedPath != "/tag_block") {
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            for (index in 0 until form.size) addFormDataPart(form.name(index), form.value(index))
        }.build()
        builder.removeHeader("Content-Type").removeHeader("Content-Length")
            .method(method, multipart)
    }
    return builder.build()
}

/**
 * Align SDK domain-server fetch order (index 0 -> index 1) with the official client
 * (Hong Kong mirror first, Singapore mirror second) by swapping the first two entries of
 * `JmConstants.API_URL_DOMAIN_SERVER_LIST`.
 */
internal fun Request.withOfficialDomainServerOrder(
    serverUrls: List<String> = io.github.jukomu.jmcomic.core.constant.JmConstants.API_URL_DOMAIN_SERVER_LIST,
): Request {
    if (!url.isHttps || serverUrls.size < 2) return this
    val first = serverUrls[0].toHttpUrlOrNull() ?: return this
    val second = serverUrls[1].toHttpUrlOrNull() ?: return this
    if (url.encodedPath != first.encodedPath && url.encodedPath != second.encodedPath) return this
    val target = when {
        url.host.equals(first.host, ignoreCase = true) -> second
        url.host.equals(second.host, ignoreCase = true) -> first
        else -> return this
    }
    return newBuilder()
        .url(url.newBuilder().host(target.host).encodedPath(target.encodedPath).build())
        .build()
}

/**
 * Official v2.1.14 excludes "線路5" (`*.me` utc mirror) from automatic route selection.
 * Falls back to the original list only if filtering would leave the pool empty.
 */
internal fun filterOfficialApiDomains(domains: Collection<String>): List<String> {
    val distinct = domains.filter { it.isNotBlank() }.distinct()
    val filtered = distinct.filterNot { host ->
        val normalized = host.lowercase()
        normalized.endsWith(".me") && normalized.contains("utc")
    }
    return filtered.ifEmpty { distinct }
}

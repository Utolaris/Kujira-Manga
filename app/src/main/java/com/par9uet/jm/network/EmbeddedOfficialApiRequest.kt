@file:Suppress("GetInstance")

package com.par9uet.jm.network

import com.google.gson.JsonParser
import com.par9uet.jm.core.network.OfficialApiSignature
import com.par9uet.jm.utils.md5
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

internal fun Request.Builder.signOfficialApi(timestamp: String): Request.Builder =
    header("Token", OfficialApiSignature.token(timestamp))
        .header("Tokenparam", OfficialApiSignature.tokenParam(timestamp))
        .header(OfficialApiSignature.HEADER_X_REQUESTED_WITH, OfficialApiSignature.REQUESTED_WITH)

/** 章节和签到只接受 JSON 对象。业务结果在解密成功后判定，失败时不重放请求。 */
internal fun decryptOfficialObject(encoded: String, timestamp: String): String? {
    for (secret in OfficialApiSignature.responseSecrets) {
        try {
            val decoded = JmCryptoTool.decryptApiResponse(encoded, timestamp, secret)
            if (JsonParser.parseString(decoded).isJsonObject) return decoded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A wrong key may either fail decryption or produce invalid JSON.
        }
    }
    return null
}

/** Align SDK API headers and form posts with the official WebView client. */
internal fun Request.withOfficialApiRequest(
    apiDomains: Collection<String>,
    timestamp: String = OfficialApiSignature.processTimestamp,
): Request {
    if (!url.isHttps || url.host !in apiDomains) return this
    if (header("tokenparam")?.substringBefore(',')?.isNotEmpty() != true) return this
    val builder = newBuilder().signOfficialApi(timestamp)

    // Official fetchPost sends FormData for these API calls. SDK response decryption still
    // uses its original per-request timestamp, so the interceptor re-encrypts responses back
    // when timestamp != sdkTimestamp.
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
 * Re-encrypts `data` from [fixedTimestamp] (with dual-salt decryption matching JMComic3 v2.1.14)
 * back to [sdkTimestamp] using the SDK's primary secret so `JmApiResponse` can decode it.
 */
internal fun Response.reencryptOfficialResponseForSdk(
    sdkTimestamp: String?,
    fixedTimestamp: String = OfficialApiSignature.processTimestamp,
): Response {
    if (sdkTimestamp.isNullOrBlank() || sdkTimestamp == fixedTimestamp || !isSuccessful) return this
    val contentType = body.contentType()
    if (contentType != null && contentType.type != "text" && !contentType.subtype.contains("json", ignoreCase = true)) {
        return this
    }
    val rawBytes = body.bytes()
    fun unchanged(): Response = newBuilder().body(rawBytes.toResponseBody(contentType)).build()
    val text = rawBytes.toString(Charsets.UTF_8).trim()
    if (!text.startsWith("{")) return unchanged()
    val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return unchanged()
    val code = json.get("code")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
    if (code != 200) return unchanged()
    val encoded = json.get("data")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    if (encoded.isNullOrBlank() || encoded == "[]" || encoded == "null") return unchanged()
    val decoded = decryptOfficialJson(encoded, fixedTimestamp) ?: return unchanged()
    val reencrypted = runCatching {
        encryptOfficialPayload(decoded, sdkTimestamp, OfficialApiSignature.SECRET)
    }.getOrNull() ?: return unchanged()
    json.addProperty("data", reencrypted)
    return newBuilder()
        .body(json.toString().toResponseBody(contentType))
        .removeHeader("Content-Length")
        .build()
}

private fun decryptOfficialJson(encoded: String, timestamp: String): String? {
    for (secret in OfficialApiSignature.responseSecrets) {
        try {
            val decoded = JmCryptoTool.decryptApiResponse(encoded, timestamp, secret)
            val parsed = JsonParser.parseString(decoded)
            if (parsed.isJsonObject || parsed.isJsonArray) return decoded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A wrong key may either fail decryption or produce invalid JSON.
        }
    }
    return null
}

private fun encryptOfficialPayload(plainText: String, timestamp: String, secret: String): String {
    val key = md5(timestamp + secret).toByteArray(Charsets.UTF_8)
    val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
    return Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)))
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

package com.par9uet.jm.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.par9uet.jm.core.network.OfficialApiSignature
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool
import kotlinx.coroutines.CancellationException

/** The SDK maps login identity and AVS but discards `data.jwttoken`. */
internal fun officialLoginJwt(envelope: JsonObject, tokenParam: String?): String? {
    if (envelope.get("code")?.asInt != 200) return null
    val data = envelope.get("data") ?: return null
    val payload = when {
        data.isJsonObject -> data.asJsonObject
        data.isJsonPrimitive && data.asJsonPrimitive.isString -> {
            val timestamp = tokenParam?.substringBefore(',')?.takeIf { it.isNotEmpty() } ?: return null
            decryptLoginPayload(data.asString, timestamp) ?: return null
        }
        else -> return null
    }
    return payload.get("jwttoken")?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
}

/** Official HttpUtil tries the primary salt and then the fallback salt for the same response. */
private fun decryptLoginPayload(encoded: String, timestamp: String): JsonObject? {
    for (secret in OfficialApiSignature.responseSecrets) {
        try {
            val decoded = JmCryptoTool.decryptApiResponse(encoded, timestamp, secret)
            val parsed = runCatching { JsonParser.parseString(decoded) }.getOrNull()
            if (parsed != null && parsed.isJsonObject) return parsed.asJsonObject
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A wrong key may either throw or produce invalid JSON; try the next salt.
        }
    }
    return null
}

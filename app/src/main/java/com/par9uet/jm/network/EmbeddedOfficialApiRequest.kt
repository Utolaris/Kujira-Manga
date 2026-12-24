package com.par9uet.jm.network

import com.google.gson.JsonParser
import com.par9uet.jm.core.network.OfficialApiSignature
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool
import kotlinx.coroutines.CancellationException
import okhttp3.Request

internal fun Request.Builder.signOfficialApi(timestamp: String): Request.Builder =
    header("Token", OfficialApiSignature.token(timestamp))
        .header("Tokenparam", OfficialApiSignature.tokenParam(timestamp))

internal fun decryptOfficialJson(encoded: String, timestamp: String): String? {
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

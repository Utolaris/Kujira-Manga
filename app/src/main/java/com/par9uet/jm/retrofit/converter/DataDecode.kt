@file:Suppress("GetInstance")

package com.par9uet.jm.retrofit.converter

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal fun decryptData(str: String, responseKeys: List<String> = PublicApiSignature.responseKeys): JsonElement {
    // The API may wrap Base64 lines. Use the same decoder in Android and JVM tests.
    val encryptedBytes = Base64.getMimeDecoder().decode(str)
    var lastError: Exception? = null
    for (decryptKey in responseKeys) {
        try {
            val secretKey = SecretKeySpec(decryptKey.toByteArray(Charsets.UTF_8), "AES")
            // Remote API payload format requires AES/ECB; switching modes breaks decryptData().
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            val decryptedBytes = cipher.doFinal(encryptedBytes)
            val text = String(decryptedBytes, Charsets.UTF_8)
            // A wrong key can still yield valid PKCS padding. Only accept a public API payload.
            if (text.isBlank()) continue
            val data = JsonParser.parseString(text)
            if (data.isJsonArray || data.isJsonObject || data.isJsonNull) return data
        } catch (error: GeneralSecurityException) {
            lastError = error
        } catch (error: JsonParseException) {
            lastError = error
        }
    }
    throw lastError ?: IllegalStateException("响应解密失败")
}

@file:Suppress("GetInstance")

package com.par9uet.jm.retrofit.converter

import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal fun decryptData(str: String): String {
    val encryptedBytes = android.util.Base64.decode(str, android.util.Base64.DEFAULT)
    var lastError: GeneralSecurityException? = null
    for (decryptKey in PublicApiSignature.responseKeys) {
        try {
            val secretKey = SecretKeySpec(decryptKey.toByteArray(Charsets.UTF_8), "AES")
            // Remote API payload format requires AES/ECB; switching modes breaks decryptData().
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            val decryptedBytes = cipher.doFinal(encryptedBytes)
            val text = String(decryptedBytes, Charsets.UTF_8)
            if (text.isNotBlank()) return text
        } catch (error: GeneralSecurityException) {
            lastError = error
        }
    }
    throw lastError ?: IllegalStateException("响应解密失败")
}

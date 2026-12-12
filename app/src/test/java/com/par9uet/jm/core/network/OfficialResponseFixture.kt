package com.par9uet.jm.core.network

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Mirror the server independently of the client key derivation. */
internal fun encryptOfficialResponse(
    payload: String,
    timestamp: String,
    secret: String = OfficialApiSignature.SECRET,
): String {
    val key = MessageDigest.getInstance("MD5")
        .digest((timestamp + secret).toByteArray())
        .joinToString("") { "%02x".format(it) }
    val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"))
    return Base64.getEncoder().encodeToString(cipher.doFinal(payload.toByteArray()))
}

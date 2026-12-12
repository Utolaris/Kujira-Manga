package com.par9uet.jm.retrofit

import com.par9uet.jm.core.network.OfficialApiSignature
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import com.par9uet.jm.utils.md5
import org.junit.Assert.assertEquals
import org.junit.Test

class PublicApiSignatureTest {
    @Test
    fun requestAndResponseKeepOneTimestampAndOfficialKeyOrder() {
        val ts = PublicApiSignature.timestamp
        val primary = md5("${ts}185Hcomic3PAPP7R")
        assertEquals("$ts,2.1.14", PublicApiSignature.tokenParam)
        assertEquals(primary, PublicApiSignature.token)
        assertEquals(OfficialApiSignature.token(ts), PublicApiSignature.token)
        assertEquals(listOf(primary, md5("${ts}18comicAPPContent")), PublicApiSignature.responseKeys)
    }
}

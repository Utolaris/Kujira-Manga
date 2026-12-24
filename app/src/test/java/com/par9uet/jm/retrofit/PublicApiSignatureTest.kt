package com.par9uet.jm.retrofit

import com.par9uet.jm.core.network.OfficialApiSignature
import com.par9uet.jm.core.network.encryptOfficialResponse
import com.par9uet.jm.retrofit.converter.decryptData
import com.par9uet.jm.retrofit.protocol.PublicApiSignature
import com.par9uet.jm.utils.md5
import org.junit.Assert.assertEquals
import org.junit.Test

class PublicApiSignatureTest {
    @Test
    fun fallsBackWhenTheWrongKeyProducesValidPaddingButNotJson() {
        // This timestamp makes the primary key produce 15 garbage bytes with valid padding.
        val ts = "1700000059"
        val encoded = encryptOfficialResponse("[]", ts, OfficialApiSignature.FALLBACK_SECRET)
        assertEquals(0, decryptData(encoded, OfficialApiSignature.responseKeys(ts)).asJsonArray.size())
    }

    @Test
    fun requestAndResponseKeepOneTimestampAndOfficialKeyOrder() {
        val ts = PublicApiSignature.timestamp
        assertEquals(OfficialApiSignature.processTimestamp, ts)
        val primary = md5("${ts}185Hcomic3PAPP7R")
        assertEquals("$ts,2.1.15", PublicApiSignature.tokenParam)
        assertEquals(md5("${ts}18comicAPP"), PublicApiSignature.token)
        assertEquals(OfficialApiSignature.token(ts), PublicApiSignature.token)
        assertEquals(listOf(primary, md5("${ts}18comicAPPContent")), PublicApiSignature.responseKeys)
    }
}

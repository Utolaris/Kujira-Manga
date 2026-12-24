package com.par9uet.jm.network

import com.par9uet.jm.core.network.encryptOfficialResponse
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfficialLoginJwtTest {
    @Test fun `extracts JWT from official encrypted login response`() {
        val timestamp = "1700000000"
        val payload = "{\"uid\":7,\"s\":\"session\",\"jwttoken\":\"jwt-value\"}"
        val encrypted = encryptOfficialResponse(payload, timestamp)
        val envelope = JsonParser.parseString("{\"code\":200,\"data\":\"$encrypted\"}").asJsonObject

        assertEquals("jwt-value", officialLoginJwt(envelope, "$timestamp,2.1.15"))
        assertNull(officialLoginJwt(envelope, null))
    }

    @Test fun `extracts JWT when server uses the fallback response salt`() {
        val timestamp = "1700000000"
        val payload = "{\"uid\":7,\"s\":\"session\",\"jwttoken\":\"jwt-value\"}"
        val encrypted = encryptOfficialResponse(payload, timestamp, com.par9uet.jm.core.network.OfficialApiSignature.FALLBACK_SECRET)
        val envelope = JsonParser.parseString("{\"code\":200,\"data\":\"$encrypted\"}").asJsonObject

        assertEquals("jwt-value", officialLoginJwt(envelope, "$timestamp,2.1.15"))
    }

    @Test fun `does not use token from rejected login`() {
        val envelope = JsonParser.parseString("{\"code\":401,\"data\":{\"jwttoken\":\"old\"}}").asJsonObject
        assertNull(officialLoginJwt(envelope, "1700000000,2.1.8"))
    }
}

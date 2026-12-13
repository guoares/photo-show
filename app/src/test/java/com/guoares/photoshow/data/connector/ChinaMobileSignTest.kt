package com.guoares.photoshow.data.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChinaMobileSignTest {

    @Test
    fun `calSign produces deterministic uppercase 32-char MD5 hex`() {
        val body = """{"parentFileId":"/"}"""
        val s1 = ChinaMobileSigner.calSign(body, "2026-12-13 03:00:00", "abcdef1234567890")
        val s2 = ChinaMobileSigner.calSign(body, "2026-12-13 03:00:00", "abcdef1234567890")
        assertEquals(32, s1.length)
        assertEquals(s1, s2)
        assertEquals(s1.uppercase(), s1)
    }

    @Test
    fun `encodeURIComponent matches JavaScript encoding rules`() {
        val raw = "a b!*'()~"
        val encoded = ChinaMobileSigner.encodeURIComponent(raw)
        assertEquals("a%20b!*'()~", encoded)
    }

    @Test
    fun `parseAuthorization decodes Basic token and expiration millis`() {
        val rawInner = "WEB:13800138000:part0|part1|part2|1893456000000"
        val b64 = ChinaMobileSigner.base64Encode(rawInner.toByteArray(Charsets.UTF_8))
        val parsed = ChinaMobileSigner.parseAuthorization("Basic $b64")
        assertNotNull(parsed)
        assertEquals("WEB", parsed!!.prefix)
        assertEquals("13800138000", parsed.account)
        assertEquals(1893456000000L, parsed.expiresAtMs)
        assertEquals(b64, parsed.rawCleanToken)

        assertNull(ChinaMobileSigner.parseAuthorization("invalid"))
    }
}

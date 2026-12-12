package com.wearos.ancsbridge.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAuthHelperTest {

    @Test
    fun `generateSessionPin produces 6 numeric digits`() {
        repeat(20) {
            val pin = WebAuthHelper.generateSessionPin()
            assertEquals(6, pin.length)
            assertTrue(pin.all { it.isDigit() })
        }
    }

    @Test
    fun `stripQuery and extractQueryParam parse paths accurately`() {
        assertEquals("/api/status", WebAuthHelper.stripQuery("/api/status?t=123"))
        assertEquals("/", WebAuthHelper.stripQuery("/?pin=482910"))
        assertEquals("482910", WebAuthHelper.extractQueryParam("/?foo=bar&pin=482910", "pin"))
        assertNull(WebAuthHelper.extractQueryParam("/api/status", "pin"))
    }

    @Test
    fun `extractCookie extracts named cookie safely`() {
        val header = "theme=dark; wearnow_auth=654321; other=abc"
        assertEquals("654321", WebAuthHelper.extractCookie(header, WebAuthHelper.COOKIE_NAME))
        assertNull(WebAuthHelper.extractCookie(header, "missing"))
        assertNull(WebAuthHelper.extractCookie(null, WebAuthHelper.COOKIE_NAME))
    }

    @Test
    fun `isAuthorized accepts valid cookie header or query pin and rejects others`() {
        val pin = "482910"

        assertTrue(WebAuthHelper.isAuthorized(pin, "wearnow_auth=482910", null, "/api/status"))
        assertTrue(WebAuthHelper.isAuthorized(pin, null, "482910", "/api/status"))
        assertTrue(WebAuthHelper.isAuthorized(pin, null, null, "/?pin=482910"))

        assertFalse(WebAuthHelper.isAuthorized(pin, "wearnow_auth=000000", null, "/api/status"))
        assertFalse(WebAuthHelper.isAuthorized(pin, null, "123456", "/api/status"))
        assertFalse(WebAuthHelper.isAuthorized(pin, null, null, "/api/status"))
        assertFalse(WebAuthHelper.isAuthorized(null, "wearnow_auth=482910", "482910", "/?pin=482910"))
    }

    @Test
    fun `maxAllowedBodyBytes enforces tiered limits per endpoint`() {
        assertEquals(WebAuthHelper.MAX_APK_UPLOAD_BYTES, WebAuthHelper.maxAllowedBodyBytes("/api/upload-apk"))
        assertEquals(WebAuthHelper.MAX_MEDIA_BODY_BYTES, WebAuthHelper.maxAllowedBodyBytes("/api/bulk-upload-avatars"))
        assertEquals(WebAuthHelper.MAX_MEDIA_BODY_BYTES, WebAuthHelper.maxAllowedBodyBytes("/api/upload-avatar"))
        assertEquals(WebAuthHelper.MAX_MEDIA_BODY_BYTES, WebAuthHelper.maxAllowedBodyBytes("/api/push-media"))
        assertEquals(WebAuthHelper.MAX_DEFAULT_BODY_BYTES, WebAuthHelper.maxAllowedBodyBytes("/api/filter"))
    }
}

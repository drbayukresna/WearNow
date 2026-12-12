package com.wearos.ancsbridge.web

import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Pure JVM-testable security & HTTP request helper for [WearWebServer].
 */
object WebAuthHelper {

    const val COOKIE_NAME = "wearnow_auth"
    const val HEADER_PIN = "X-WearNow-Pin"

    const val MAX_DEFAULT_BODY_BYTES = 256 * 1024
    const val MAX_MEDIA_BODY_BYTES = 10 * 1024 * 1024
    const val MAX_APK_UPLOAD_BYTES = 40 * 1024 * 1024

    fun generateSessionPin(random: SecureRandom = SecureRandom()): String {
        val code = random.nextInt(1_000_000)
        return String.format(Locale.US, "%06d", code)
    }

    fun stripQuery(rawPath: String): String {
        val idx = rawPath.indexOf('?')
        return if (idx >= 0) rawPath.substring(0, idx) else rawPath
    }

    fun extractQueryParam(rawPath: String, key: String): String? {
        val idx = rawPath.indexOf('?')
        if (idx < 0 || idx + 1 >= rawPath.length) return null
        val query = rawPath.substring(idx + 1)
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawName = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (decodedName == key) {
                val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
                return runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal).trim()
            }
        }
        return null
    }

    fun extractCookie(cookieHeader: String?, name: String): String? {
        if (cookieHeader.isNullOrBlank()) return null
        for (part in cookieHeader.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val cookieName = trimmed.substring(0, eqIdx).trim()
            if (cookieName == name) {
                return trimmed.substring(eqIdx + 1).trim()
            }
        }
        return null
    }

    fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            a.trim().toByteArray(Charsets.UTF_8),
            b.trim().toByteArray(Charsets.UTF_8)
        )
    }

    fun isAuthorized(
        expectedPin: String?,
        cookieHeader: String?,
        pinHeader: String?,
        rawPath: String
    ): Boolean {
        if (expectedPin.isNullOrBlank()) return false
        val cookiePin = extractCookie(cookieHeader, COOKIE_NAME)
        if (constantTimeEquals(expectedPin, cookiePin)) return true
        if (constantTimeEquals(expectedPin, pinHeader)) return true
        val queryPin = extractQueryParam(rawPath, "pin")
        if (constantTimeEquals(expectedPin, queryPin)) return true
        return false
    }

    fun maxAllowedBodyBytes(cleanPath: String): Int = when {
        cleanPath == "/api/upload-apk" -> MAX_APK_UPLOAD_BYTES
        cleanPath == "/api/upload-avatar" ||
            cleanPath == "/api/bulk-upload-avatars" ||
            cleanPath == "/api/push-media" -> MAX_MEDIA_BODY_BYTES
        else -> MAX_DEFAULT_BODY_BYTES
    }
}

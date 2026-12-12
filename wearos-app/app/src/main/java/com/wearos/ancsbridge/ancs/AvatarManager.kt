package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import android.util.LruCache
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * Manages profile pictures and avatars for WearBridge notifications.
 *
 * Pipeline:
 * 1. Memory LruCache (0ms instant recall)
 * 2. Custom / Web-Uploaded Avatars on local disk cache
 * 3. Galaxy Watch Google Contacts lookup (`ContactsContract` by name and PhoneLookup)
 * 4. Telegram & Public Web Avatars (auto-fetched over Wi-Fi)
 * 5. Dynamic Vibrant Monogram Profile Picture (Two-tone gradient + clean initials)
 * 6. Authentic corner-badging with official App Store icon (WhatsApp, Telegram, etc.)
 */
object AvatarManager {

    private const val TAG = "AvatarManager"
    private const val AVATAR_SIZE = 120

    // Memory LRU Cache: holds up to 60 resolved bitmaps for 60 FPS butter-smooth scroll
    private val memoryCache = object : LruCache<String, Bitmap>(60) {}

    private val AVATAR_GRADIENTS = arrayOf(
        Pair(0xFF3B82F6.toInt(), 0xFF1D4ED8.toInt()), // Sapphire Blue
        Pair(0xFF10B981.toInt(), 0xFF047857.toInt()), // Emerald Green
        Pair(0xFF8B5CF6.toInt(), 0xFF6D28D9.toInt()), // Royal Violet
        Pair(0xFFF59E0B.toInt(), 0xFFB45309.toInt()), // Sunset Amber
        Pair(0xFFEC4899.toInt(), 0xFFBE185D.toInt()), // Rose Pink
        Pair(0xFF06B6D4.toInt(), 0xFF0E7490.toInt()), // Cyan Teal
        Pair(0xFFEF4444.toInt(), 0xFFB91C1C.toInt()), // Crimson Red
        Pair(0xFF6366F1.toInt(), 0xFF4338CA.toInt()), // Deep Indigo
        Pair(0xFF14B8A6.toInt(), 0xFF0F766E.toInt())  // Marine Teal
    )

    private val CHAT_APPS = setOf(
        "net.whatsapp.WhatsApp",
        "net.whatsapp.WhatsAppSMB",
        "ph.telegra.Telegraph",
        "com.apple.MobileSMS",
        "com.apple.mobilephone",
        "com.apple.facetime",
        "com.burbn.instagram",
        "com.facebook.Messenger",
        "org.whispersystems.signal",
        "com.tencent.xin",
        "jp.naver.line",
        "com.skype.skype",
        "com.viber",
        "com.google.chat",
        "com.discord",
        "com.tinyspeck.chatlyio"
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Determines whether an app is a communication / person-to-person app.
     */
    fun isCommunicationApp(appIdentifier: String, categoryId: Int): Boolean {
        if (categoryId == 1 || categoryId == 4) return true // 1 = IncomingCall, 4 = Social
        return CHAT_APPS.any { appIdentifier.contains(it, ignoreCase = true) } ||
            appIdentifier.contains("whatsapp", ignoreCase = true) ||
            appIdentifier.contains("telegram", ignoreCase = true) ||
            appIdentifier.contains("messenger", ignoreCase = true) ||
            appIdentifier.contains("message", ignoreCase = true) ||
            appIdentifier.contains("chat", ignoreCase = true)
    }

    /**
     * Resolves the authentic profile picture for a notification.
     * Ensures notifications from people always show a personal profile picture,
     * badged with the official app icon in the corner.
     */
    fun getAvatar(
        context: Context,
        appIdentifier: String,
        senderName: String,
        subtitle: String?,
        categoryId: Int = 0
    ): Bitmap {
        val cleanName = senderName.trim()
        val memKey = "${appIdentifier}_${cleanName}_$categoryId"
        memoryCache.get(memKey)?.let { return it }

        val appIcon = AppIconManager.getAppIcon(context, appIdentifier, categoryId)
        val isComm = isCommunicationApp(appIdentifier, categoryId)

        // Non-communication apps without a person name -> return official App Store icon
        if (!isComm && cleanName.isBlank()) {
            memoryCache.put(memKey, appIcon)
            return appIcon
        }

        val cacheKey = cleanName.lowercase().replace(Regex("[^a-z0-9]"), "_")

        // 1. Check local disk cache (Custom uploaded or scraped photo)
        getCachedAvatar(context, cacheKey)?.let { photo ->
            val result = if (isComm) createBadgedAvatar(photo, appIcon) else photo
            memoryCache.put(memKey, result)
            return result
        }

        // 2. Check Galaxy Watch Google Contacts
        try {
            getContactPhoto(context, cleanName)?.let { photo ->
                saveAvatarToDisk(context, cacheKey, photo)
                val result = if (isComm) createBadgedAvatar(photo, appIcon) else photo
                memoryCache.put(memKey, result)
                return result
            }
        } catch (e: Exception) {
            Log.d(TAG, "Contacts lookup error: ${e.message}")
        }

        // 3. If Telegram, trigger background scraper
        if (appIdentifier.contains("telegram", ignoreCase = true) &&
            (cleanName.startsWith("@") || subtitle?.startsWith("@") == true)) {
            val username = if (cleanName.startsWith("@")) cleanName else subtitle ?: ""
            scope.launch { fetchTelegramAvatar(context, username) }
        }

        // 4. Communication Apps: Generate authentic two-tone Personal Monogram Profile Picture with App Badge
        if (isComm) {
            val monogram = createMonogramAvatar(cleanName.ifEmpty { subtitle ?: "User" })
            val result = createBadgedAvatar(monogram, appIcon)
            memoryCache.put(memKey, result)
            return result
        }

        // 5. General apps fallback: Official App Store squircle icon
        memoryCache.put(memKey, appIcon)
        return appIcon
    }

    /**
     * Checks local disk cache for an avatar.
     */
    fun getCachedAvatar(context: Context, key: String): Bitmap? {
        val dir = File(context.filesDir, "avatars")
        val file = File(dir, "$key.png")
        if (file.exists()) {
            try {
                return BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Exception) {}
        }
        return null
    }

    /**
     * Saves a bitmap avatar to the local cache.
     */
    fun saveAvatarToDisk(context: Context, key: String, bitmap: Bitmap) {
        try {
            val dir = File(context.filesDir, "avatars")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "$key.png")
            val circular = getCircularBitmap(bitmap)
            FileOutputStream(file).use { out ->
                circular.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            Log.i(TAG, "Saved avatar for key: $key")
        } catch (e: Exception) {
            Log.w(TAG, "Error saving avatar: ${e.message}")
        }
    }

    /**
     * Lists all custom cached avatar keys.
     */
    fun listSavedAvatars(context: Context): List<String> {
        val dir = File(context.filesDir, "avatars")
        if (!dir.exists()) return emptyList()
        return dir.listFiles { file -> file.extension.equals("png", ignoreCase = true) }
            ?.map { it.nameWithoutExtension }
            ?.sorted() ?: emptyList()
    }

    /**
     * Deletes a cached avatar by key.
     */
    fun deleteAvatar(context: Context, key: String): Boolean {
        val dir = File(context.filesDir, "avatars")
        val file = File(dir, "$key.png")
        memoryCache.evictAll()
        return if (file.exists()) file.delete() else false
    }

    /**
     * Looks up contact photo in Galaxy Watch Google Contacts.
     * Supports both PhoneLookup (for numbers) and Contact URI (for names/nicknames).
     */
    private fun getContactPhoto(context: Context, displayName: String): Bitmap? {
        if (displayName.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }

        try {
            // A. If displayName has digits (Phone number), search via PhoneLookup
            val digitCount = displayName.count { it.isDigit() }
            if (digitCount >= 6) {
                val phoneUri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(displayName)
                )
                val projection = arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.PHOTO_URI)
                context.contentResolver.query(phoneUri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val photoUriIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
                        if (photoUriIndex >= 0) {
                            val photoUriStr = cursor.getString(photoUriIndex)
                            if (!photoUriStr.isNullOrBlank()) {
                                context.contentResolver.openInputStream(Uri.parse(photoUriStr))?.use { stream ->
                                    val bmp = BitmapFactory.decodeStream(stream)
                                    if (bmp != null) return getCircularBitmap(bmp)
                                }
                            }
                        }
                    }
                }
            }

            // B. Search Contacts by exact displayName
            queryContactUri(context, displayName)?.let { return it }

            // C. Search Contacts by cleaned displayName (without emojis or brackets)
            val cleaned = displayName.replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
            if (cleaned.isNotBlank() && cleaned != displayName) {
                queryContactUri(context, cleaned)?.let { return it }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Contacts photo lookup failed: ${e.message}")
        }
        return null
    }

    private fun queryContactUri(context: Context, query: String): Bitmap? {
        val uri = Uri.withAppendedPath(
            ContactsContract.Contacts.CONTENT_FILTER_URI,
            Uri.encode(query)
        )
        val projection = arrayOf(ContactsContract.Contacts._ID)
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idIndex = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                if (idIndex >= 0) {
                    val contactId = cursor.getLong(idIndex)
                    val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
                    val photoStream = ContactsContract.Contacts.openContactPhotoInputStream(
                        context.contentResolver,
                        contactUri,
                        true
                    )
                    if (photoStream != null) {
                        photoStream.use { stream ->
                            val decoded = BitmapFactory.decodeStream(stream)
                            if (decoded != null) {
                                return getCircularBitmap(decoded)
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * Auto-fetches public avatar from Telegram (t.me/username) over Wi-Fi.
     */
    suspend fun fetchTelegramAvatar(context: Context, username: String): Bitmap? = withContext(Dispatchers.IO) {
        val cleanUser = username.removePrefix("@").trim()
        if (cleanUser.length < 3) return@withContext null

        try {
            val url = URL("https://t.me/$cleanUser")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")

            val html = conn.inputStream.bufferedReader().use { it.readText() }
            val match = Regex("""property="og:image" content="([^"]+)"""").find(html)
            val imgUrl = match?.groupValues?.get(1)

            if (!imgUrl.isNullOrBlank() && !imgUrl.contains("telegram-logo")) {
                val imgConn = URL(imgUrl).openConnection() as HttpURLConnection
                imgConn.connectTimeout = 3000
                val bmp = BitmapFactory.decodeStream(imgConn.inputStream)
                if (bmp != null) {
                    val circular = getCircularBitmap(bmp)
                    saveAvatarToDisk(context, cleanUser.lowercase(), circular)
                    memoryCache.evictAll()
                    return@withContext circular
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Telegram avatar fetch error: ${e.message}")
        }
        return@withContext null
    }

    /**
     * Creates a circular bitmap with dynamic two-tone gradient and contact monogram initials.
     */
    fun createMonogramAvatar(name: String): Bitmap {
        val bitmap = Bitmap.createBitmap(AVATAR_SIZE, AVATAR_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val colorIndex = abs(name.hashCode()) % AVATAR_GRADIENTS.size
        val (colorStart, colorEnd) = AVATAR_GRADIENTS[colorIndex]

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, AVATAR_SIZE.toFloat(),
                colorStart, colorEnd,
                Shader.TileMode.CLAMP
            )
            style = Paint.Style.FILL
        }
        val radius = AVATAR_SIZE / 2f
        canvas.drawCircle(radius, radius, radius, bgPaint)

        // Draw clean bold initials
        val initials = extractInitials(name)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (initials.length > 1) 46f else 54f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        val textBounds = Rect()
        textPaint.getTextBounds(initials, 0, initials.length, textBounds)
        val y = radius + (textBounds.height() / 2f) - textBounds.bottom
        canvas.drawText(initials, radius, y, textPaint)

        return bitmap
    }

    /**
     * Stamped Badged Avatar:
     * - Base: Person Profile Picture (Contact Photo or Monogram Initials)
     * - Corner Badge: 36x36 official App Store icon (WhatsApp, Telegram, etc.) with dark ring.
     */
    fun createBadgedAvatar(baseAvatar: Bitmap, appIcon: Bitmap): Bitmap {
        val size = AVATAR_SIZE
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        // 1. Draw circular person avatar (120x120)
        val scaledBase = if (baseAvatar.width != size || baseAvatar.height != size) {
            Bitmap.createScaledBitmap(baseAvatar, size, size, true)
        } else baseAvatar
        val circularBase = getCircularBitmap(scaledBase)
        canvas.drawBitmap(circularBase, 0f, 0f, null)

        // 2. Draw small App Icon badge in bottom-right corner (38x38)
        val badgeSize = 38
        val badgeMargin = 2
        val badgeLeft = (size - badgeSize - badgeMargin).toFloat()
        val badgeTop = (size - badgeSize - badgeMargin).toFloat()

        // Background separation ring around badge
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            style = Paint.Style.FILL
        }
        val badgeRadius = badgeSize / 2f
        canvas.drawCircle(badgeLeft + badgeRadius, badgeTop + badgeRadius, badgeRadius + 2.5f, ringPaint)

        // Scaled and rounded app icon badge
        val scaledBadge = Bitmap.createScaledBitmap(appIcon, badgeSize, badgeSize, true)
        val circularBadge = getCircularBitmap(scaledBadge)
        canvas.drawBitmap(circularBadge, badgeLeft, badgeTop, null)

        return output
    }

    fun getCircularBitmap(bitmap: Bitmap): Bitmap {
        val size = minOf(bitmap.width, bitmap.height)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, size, size)
        val rectF = RectF(rect)

        canvas.drawARGB(0, 0, 0, 0)
        canvas.drawOval(rectF, paint)

        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val srcRect = Rect(
            (bitmap.width - size) / 2,
            (bitmap.height - size) / 2,
            (bitmap.width + size) / 2,
            (bitmap.height + size) / 2
        )
        canvas.drawBitmap(bitmap, srcRect, rect, paint)

        return output
    }

    private fun extractInitials(name: String): String {
        val clean = name.trim().replace(Regex("[^\\p{L}\\p{N} ]"), "")
        if (clean.isBlank()) return "?"
        val parts = clean.split(" ").filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0][0].uppercaseChar()}${parts[1][0].uppercaseChar()}"
            parts.isNotEmpty() && parts[0].isNotEmpty() -> "${parts[0][0].uppercaseChar()}"
            else -> "?"
        }
    }
}

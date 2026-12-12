package com.wearos.ancsbridge.ancs

import android.content.Context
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
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import android.util.LruCache
import androidx.core.content.ContextCompat
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.model.AppFilterManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * High-Performance Official App Icon Manager & Auto-Scraper.
 * - Retrieves authentic, full-color official Apple App Store icons (via iTunes Search API).
 * - Stores in memory LruCache (0ms access) + persistent disk cache.
 * - Automatically scrapes missing icons in the background over Wi-Fi.
 * - Renders authentic Apple iOS squircle icons for native system apps.
 */
object AppIconManager {

    private const val TAG = "AppIconManager"
    private const val ICON_SIZE = 120
    private const val SCRAPE_FAILURE_COOLDOWN_MS = 24L * 60L * 60L * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Memory cache for zero-latency notification rendering
    private val memoryCache = object : LruCache<String, Bitmap>(64) {}
    private val failedScrapeTimestamps = ConcurrentHashMap<String, Long>()

    // Apple Native System Apps Gradient Palette (Authentic iOS System Design)
    private val appleNativeGradients = mapOf(
        "com.apple.MobileSMS" to Pair(Color.parseColor("#44D767"), Color.parseColor("#34C759")),      // iMessage Green
        "com.apple.mobilephone" to Pair(Color.parseColor("#44D767"), Color.parseColor("#34C759")),    // Phone Green
        "com.apple.facetime" to Pair(Color.parseColor("#44D767"), Color.parseColor("#34C759")),       // FaceTime
        "com.apple.mobilemail" to Pair(Color.parseColor("#3AA2F7"), Color.parseColor("#007AFF")),      // Mail Blue
        "com.apple.mobilecal" to Pair(Color.parseColor("#FFFFFF"), Color.parseColor("#F2F2F7")),       // Calendar White
        "com.apple.reminders" to Pair(Color.parseColor("#FFFFFF"), Color.parseColor("#F2F2F7")),       // Reminders
        "com.apple.mobilenotes" to Pair(Color.parseColor("#FFD60A"), Color.parseColor("#F5A623")),     // Notes Yellow
        "com.apple.Health" to Pair(Color.parseColor("#FFFFFF"), Color.parseColor("#F2F2F7")),          // Health White
        "com.apple.Fitness" to Pair(Color.parseColor("#1C1C1E"), Color.parseColor("#000000")),         // Fitness Dark
        "com.apple.camera" to Pair(Color.parseColor("#545458"), Color.parseColor("#3A3A3C")),          // Camera Gray
        "com.apple.Music" to Pair(Color.parseColor("#FA2D48"), Color.parseColor("#E01A4F")),           // Apple Music
        "com.apple.Maps" to Pair(Color.parseColor("#34C759"), Color.parseColor("#007AFF")),           // Maps
        "com.apple.Preferences" to Pair(Color.parseColor("#98989D"), Color.parseColor("#636366")),    // Settings
        "com.apple.mobiletimer" to Pair(Color.parseColor("#1C1C1E"), Color.parseColor("#000000")),    // Clock
        "com.apple.Passbook" to Pair(Color.parseColor("#1C1C1E"), Color.parseColor("#000000")),       // Wallet
        "com.apple.podcasts" to Pair(Color.parseColor("#AF52DE"), Color.parseColor("#8E44AD")),       // Podcasts Purple
        "com.apple.findmy" to Pair(Color.parseColor("#1C1C1E"), Color.parseColor("#000000"))          // Find My
    )

    /**
     * Resolves the authentic app icon for a given bundle ID:
     * 1. Memory LruCache
     * 2. Persistent Disk Cache
     * 3. Authentic Apple Native Squircle Renderer
     * 4. Background Auto-Scraper from Apple App Store
     */
    fun getAppIcon(context: Context, bundleId: String, categoryId: Int): Bitmap {
        val cleanId = bundleId.trim()
        val cacheKey = cleanId.lowercase().replace(Regex("[^a-z0-9]"), "_")

        // 1. Check memory cache (0ms)
        memoryCache.get(cacheKey)?.let { return it }

        // 2. Check disk cache
        getCachedDiskIcon(context, cacheKey)?.let {
            memoryCache.put(cacheKey, it)
            return it
        }

        // 3. Apple Native App Authentic Squircle
        if (cleanId.startsWith("com.apple.")) {
            val appleIcon = renderAppleNativeSquircle(context, cleanId, categoryId)
            saveIconToDisk(context, cacheKey, appleIcon)
            memoryCache.put(cacheKey, appleIcon)
            return appleIcon
        }

        // 4. Trigger asynchronous scraper only if Wi-Fi is active, Battery Saver is off,
        // and this bundle ID didn't fail recently within the 24h cooldown.
        val lastFail = failedScrapeTimestamps[cleanId] ?: 0L
        val inCooldown = (System.currentTimeMillis() - lastFail) < SCRAPE_FAILURE_COOLDOWN_MS
        if (!inCooldown && hasWifiInternet(context) && !AppFilterManager(context).isBatterySaverEnabled) {
            scope.launch {
                try {
                    val scraped = scrapeAndSaveAppStoreIcon(context, cleanId)
                    if (scraped == null) {
                        failedScrapeTimestamps[cleanId] = System.currentTimeMillis()
                    }
                } catch (e: Exception) {
                    failedScrapeTimestamps[cleanId] = System.currentTimeMillis()
                    Log.d(TAG, "Scraper deferred for $cleanId: ${e.message}")
                }
            }
        }

        // 5. Fallback: Authentic Brand Squircle Icon
        val fallback = renderBrandSquircle(context, cleanId, categoryId)
        memoryCache.put(cacheKey, fallback)
        return fallback
    }

    /**
     * Asynchronously scrapes the official Apple App Store icon for a bundle ID.
     */
    suspend fun scrapeAndSaveAppStoreIcon(context: Context, bundleId: String): Bitmap? = withContext(Dispatchers.IO) {
        val cleanId = bundleId.trim()
        val cacheKey = cleanId.lowercase().replace(Regex("[^a-z0-9]"), "_")

        try {
            // First check ID App Store, then fallback to global/US store
            val urlString = "https://itunes.apple.com/lookup?bundleId=$cleanId&country=id"
            var artworkUrl = fetchArtworkUrlFromItunes(urlString)

            if (artworkUrl == null) {
                // Fallback to US store
                artworkUrl = fetchArtworkUrlFromItunes("https://itunes.apple.com/lookup?bundleId=$cleanId")
            }

            if (!artworkUrl.isNullOrBlank()) {
                // Fetch higher resolution artwork (replace 100x100 with 512x512 if present)
                val highResUrl = artworkUrl.replace("100x100bb", "512x512bb")
                val iconConn = URL(highResUrl).openConnection() as HttpURLConnection
                iconConn.connectTimeout = 4000
                iconConn.readTimeout = 4000
                val downloadedBmp = BitmapFactory.decodeStream(iconConn.inputStream)

                if (downloadedBmp != null) {
                    val squircle = cropToSquircle(downloadedBmp, ICON_SIZE)
                    saveIconToDisk(context, cacheKey, squircle)
                    memoryCache.put(cacheKey, squircle)
                    Log.i(TAG, "Auto-scraped official App Store icon for $cleanId")
                    failedScrapeTimestamps.remove(cleanId)
                    return@withContext squircle
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Failed to scrape icon for $cleanId: ${e.message}")
        }
        failedScrapeTimestamps[cleanId] = System.currentTimeMillis()
        return@withContext null
    }

    private fun hasWifiInternet(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchArtworkUrlFromItunes(urlString: String): String? {
        try {
            val url = URL(urlString)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "WearNow/2.0")

            if (conn.responseCode == 200) {
                val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(jsonStr)
                val count = root.optInt("resultCount", 0)
                if (count > 0) {
                    val results = root.getJSONArray("results")
                    val item = results.getJSONObject(0)
                    return item.optString("artworkUrl512").ifBlank {
                        item.optString("artworkUrl100")
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    /**
     * Batch auto-sync for a list of apps (triggered from Web Controller).
     */
    suspend fun batchSyncIcons(context: Context, bundleIds: List<String>, onProgress: ((Int, Int) -> Unit)? = null): Int = withContext(Dispatchers.IO) {
        var successCount = 0
        bundleIds.forEachIndexed { index, id ->
            val bmp = scrapeAndSaveAppStoreIcon(context, id)
            if (bmp != null) successCount++
            onProgress?.invoke(index + 1, bundleIds.size)
        }
        return@withContext successCount
    }

    fun getCachedDiskIcon(context: Context, key: String): Bitmap? {
        val dir = File(context.filesDir, "app_icons")
        val file = File(dir, "$key.png")
        if (file.exists()) {
            try {
                return BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Exception) {}
        }
        return null
    }

    fun saveIconToDisk(context: Context, key: String, bitmap: Bitmap) {
        try {
            val dir = File(context.filesDir, "app_icons")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "$key.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error saving app icon: ${e.message}")
        }
    }

    fun listCachedIcons(context: Context): List<String> {
        val dir = File(context.filesDir, "app_icons")
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f -> f.extension.equals("png", ignoreCase = true) }
            ?.map { it.nameWithoutExtension }
            ?.sorted() ?: emptyList()
    }

    /**
     * Crops any image into an Apple Watch style squircle with smooth rounded corners.
     */
    fun cropToSquircle(source: Bitmap, targetSize: Int = ICON_SIZE): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        val cornerRadius = targetSize * 0.225f // Official Apple squircle curvature

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)

        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val srcRect = Rect(0, 0, source.width, source.height)
        val dstRect = Rect(0, 0, targetSize, targetSize)
        canvas.drawBitmap(source, srcRect, dstRect, paint)

        return output
    }

    /**
     * Renders Apple native iOS squircle icons with genuine iOS system gradients.
     */
    private fun renderAppleNativeSquircle(context: Context, bundleId: String, categoryId: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val (topColor, bottomColor) = appleNativeGradients[bundleId] ?: Pair(
            AppIconMapper.getBrandColor(bundleId, categoryId),
            AppIconMapper.getBrandColor(bundleId, categoryId)
        )

        val rect = RectF(0f, 0f, ICON_SIZE.toFloat(), ICON_SIZE.toFloat())
        val cornerRadius = ICON_SIZE * 0.225f

        val gradient = LinearGradient(
            0f, 0f, 0f, ICON_SIZE.toFloat(),
            topColor, bottomColor, Shader.TileMode.CLAMP
        )

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = gradient
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)

        // Draw glyph inside squircle
        val iconResId = AppIconMapper.getIconResId(bundleId, categoryId)
        val drawable = ContextCompat.getDrawable(context, iconResId)
        if (drawable != null) {
            val isWhiteBackground = topColor == Color.parseColor("#FFFFFF")
            val tint = if (isWhiteBackground) {
                if (bundleId.contains("Health")) Color.parseColor("#FF2D55")
                else if (bundleId.contains("cal")) Color.parseColor("#FF3B30")
                else Color.parseColor("#007AFF")
            } else Color.WHITE

            val padding = (ICON_SIZE * 0.23f).toInt()
            drawable.setBounds(padding, padding, ICON_SIZE - padding, ICON_SIZE - padding)
            drawable.setTint(tint)
            drawable.draw(canvas)
        }

        return bitmap
    }

    /**
     * Renders clean brand squircle icon for apps awaiting download.
     */
    private fun renderBrandSquircle(context: Context, bundleId: String, categoryId: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val brandColor = AppIconMapper.getBrandColor(bundleId, categoryId)
        val rect = RectF(0f, 0f, ICON_SIZE.toFloat(), ICON_SIZE.toFloat())
        val cornerRadius = ICON_SIZE * 0.225f

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = brandColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)

        val iconResId = AppIconMapper.getIconResId(bundleId, categoryId)
        val drawable = ContextCompat.getDrawable(context, iconResId)
        if (drawable != null) {
            val padding = (ICON_SIZE * 0.22f).toInt()
            drawable.setBounds(padding, padding, ICON_SIZE - padding, ICON_SIZE - padding)
            drawable.setTint(Color.WHITE)
            drawable.draw(canvas)
        }

        return bitmap
    }
}

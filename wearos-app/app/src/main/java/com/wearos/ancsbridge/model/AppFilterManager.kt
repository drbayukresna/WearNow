package com.wearos.ancsbridge.model

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Manages notification filtering and context-aware power/quiet preferences
 * so the user can control which apps and when notifications wake the watch.
 */
class AppFilterManager(context: Context) {

    data class AppItem(
        val id: String,
        val name: String,
        val allowed: Boolean
    )

    companion object {
        private const val PREFS_NAME = "wearbridge_app_filters"
        private const val KEY_FILTER_ENABLED = "filter_enabled"
        private const val KEY_ALLOWED_APPS = "allowed_apps"
        private const val KEY_KNOWN_APPS_MAP = "known_apps_map"

        // Default popular apps
        val DEFAULT_POPULAR_APPS = mapOf(
            "net.whatsapp.WhatsApp" to "WhatsApp",
            "net.whatsapp.WhatsAppSMB" to "WhatsApp Business",
            "com.apple.MobileSMS" to "iMessage / SMS",
            "com.apple.mobilephone" to "Phone Calls",
            "com.apple.facetime" to "FaceTime",
            "com.burbn.instagram" to "Instagram",
            "com.burbn.barcelona" to "Threads",
            "com.atebits.Tweetie2" to "X (Twitter)",
            "org.telegram.Telegram" to "Telegram",
            "com.google.Gmail" to "Gmail",
            "com.apple.mobilemail" to "Apple Mail",
            "com.microsoft.Office.Outlook" to "Outlook",
            "com.slack.Slack" to "Slack",
            "com.hammerandchisel.discord" to "Discord",
            "com.facebook.Messenger" to "Messenger",
            "com.facebook.Facebook" to "Facebook",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.google.ios.youtube" to "YouTube",
            "com.spotify.client" to "Spotify",
            "com.beeasy.shopee.id" to "Shopee",
            "com.shopee.id" to "Shopee",
            "com.tokopedia.Tokopedia" to "Tokopedia",
            "com.lazada.Lazada" to "Lazada",
            "com.gojek.app" to "Gojek",
            "com.grabtaxi.passenger" to "Grab",
            "com.bca" to "BCA Mobile",
            "id.co.bankmandiri.livin" to "Livin' Mandiri",
            "com.btpn.dc.jenius" to "Jenius",
            "id.co.bni.newmobile" to "BNI Mobile",
            "id.co.bri.brimo" to "BRImo",
            "id.dana" to "DANA",
            "ovo.id" to "OVO",
            "com.google.calendar" to "Google Calendar",
            "com.apple.mobilecal" to "Calendar",
            "com.apple.reminders" to "Reminders",
            "com.google.Maps" to "Google Maps",
            "com.apple.Maps" to "Apple Maps"
        )

        // Default allowed apps when filter is activated
        val DEFAULT_ALLOWED_APPS: Set<String> = DEFAULT_POPULAR_APPS.keys

        private const val MINUTES_PER_DAY = 24 * 60
        const val DEFAULT_QUIET_START_MINUTES = 23 * 60
        const val DEFAULT_QUIET_END_MINUTES = 6 * 60
        const val DEFAULT_AUTO_BATTERY_THRESHOLD = 20

        fun normalizeMinutesOfDay(minutes: Int): Int {
            val mod = minutes % MINUTES_PER_DAY
            return if (mod < 0) mod + MINUTES_PER_DAY else mod
        }

        fun formatMinutesAsHhMm(minutes: Int): String {
            val normalized = normalizeMinutesOfDay(minutes)
            return String.format(Locale.US, "%02d:%02d", normalized / 60, normalized % 60)
        }

        fun parseHhMmToMinutes(text: String): Int? {
            val parts = text.trim().split(":")
            if (parts.size != 2) return null
            val hour = parts[0].toIntOrNull() ?: return null
            val minute = parts[1].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59) return null
            return hour * 60 + minute
        }

        fun isWithinQuietHours(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
            val now = normalizeMinutesOfDay(nowMinutes)
            val start = normalizeMinutesOfDay(startMinutes)
            val end = normalizeMinutesOfDay(endMinutes)
            if (start == end) return false
            return if (start < end) {
                now in start until end
            } else {
                now >= start || now < end
            }
        }

        fun isEffectiveBatterySaverActive(
            manualEnabled: Boolean,
            autoEnabled: Boolean,
            batteryPercent: Int?,
            isCharging: Boolean,
            threshold: Int = DEFAULT_AUTO_BATTERY_THRESHOLD
        ): Boolean {
            if (manualEnabled) return true
            if (!autoEnabled || isCharging || batteryPercent == null) return false
            val clampedThreshold = threshold.coerceIn(5, 50)
            return batteryPercent in 1..clampedThreshold
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var _cachedFilterEnabled: Boolean = prefs.getBoolean(KEY_FILTER_ENABLED, false)

    var isFilterEnabled: Boolean
        get() = _cachedFilterEnabled
        set(value) {
            _cachedFilterEnabled = value
            prefs.edit().putBoolean(KEY_FILTER_ENABLED, value).apply()
        }

    fun getAllowedApps(): Set<String> {
        return prefs.getStringSet(KEY_ALLOWED_APPS, DEFAULT_ALLOWED_APPS) ?: DEFAULT_ALLOWED_APPS
    }

    /**
     * Dynamically registers an app that has sent a notification so it appears in the Web Controller.
     */
    fun registerKnownApp(appIdentifier: String, displayName: String) {
        if (appIdentifier.isBlank()) return
        val currentJson = prefs.getString(KEY_KNOWN_APPS_MAP, "{}") ?: "{}"
        try {
            val json = JSONObject(currentJson)
            if (!json.has(appIdentifier) || json.getString(appIdentifier).isBlank()) {
                val name = displayName.ifBlank { appIdentifier.substringAfterLast(".") }
                json.put(appIdentifier, name)
                prefs.edit().putString(KEY_KNOWN_APPS_MAP, json.toString()).apply()

                // If filter is currently disabled or new app, ensure it's in allowed list
                if (!isFilterEnabled) {
                    val currentAllowed = getAllowedApps().toMutableSet()
                    currentAllowed.add(appIdentifier)
                    prefs.edit().putStringSet(KEY_ALLOWED_APPS, currentAllowed).apply()
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Gets all known apps (defaults + dynamically discovered) with allowed state.
     */
    fun getKnownAppsList(): List<AppItem> {
        val allowed = getAllowedApps()
        val allAppsMap = LinkedHashMap<String, String>(DEFAULT_POPULAR_APPS)

        val dynamicJson = prefs.getString(KEY_KNOWN_APPS_MAP, "{}") ?: "{}"
        try {
            val json = JSONObject(dynamicJson)
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                allAppsMap[key] = json.getString(key)
            }
        } catch (_: Exception) {}

        return allAppsMap.map { (id, name) ->
            AppItem(
                id = id,
                name = name,
                allowed = allowed.contains(id)
            )
        }
    }

    fun isAppAllowed(appIdentifier: String): Boolean {
        // If filter is not enabled, all apps are allowed
        if (!isFilterEnabled) return true

        // Incoming phone calls and alarms should always be allowed
        if (appIdentifier == "com.apple.mobilephone" ||
            appIdentifier == "com.apple.facetime" ||
            appIdentifier == "com.apple.mobiletimer"
        ) {
            return true
        }

        val allowed = getAllowedApps()
        return allowed.contains(appIdentifier)
    }

    fun setAppAllowed(appIdentifier: String, allowed: Boolean) {
        val current = getAllowedApps().toMutableSet()
        if (allowed) {
            current.add(appIdentifier)
        } else {
            current.remove(appIdentifier)
        }
        prefs.edit().putStringSet(KEY_ALLOWED_APPS, current).apply()
    }

    var isWakeScreenEnabled: Boolean
        get() = prefs.getBoolean("wake_screen_enabled", true)
        set(value) = prefs.edit().putBoolean("wake_screen_enabled", value).apply()

    var isBatterySaverEnabled: Boolean
        get() = prefs.getBoolean("battery_saver_enabled", false)
        set(value) = prefs.edit().putBoolean("battery_saver_enabled", value).apply()

    var isOffBodyPauseEnabled: Boolean
        get() = prefs.getBoolean("off_body_pause_enabled", true)
        set(value) = prefs.edit().putBoolean("off_body_pause_enabled", value).apply()

    var isQuietHoursEnabled: Boolean
        get() = prefs.getBoolean("quiet_hours_enabled", false)
        set(value) = prefs.edit().putBoolean("quiet_hours_enabled", value).apply()

    var quietHoursStartMinutes: Int
        get() = prefs.getInt("quiet_hours_start_min", DEFAULT_QUIET_START_MINUTES).coerceIn(0, 1439)
        set(value) = prefs.edit().putInt("quiet_hours_start_min", normalizeMinutesOfDay(value)).apply()

    var quietHoursEndMinutes: Int
        get() = prefs.getInt("quiet_hours_end_min", DEFAULT_QUIET_END_MINUTES).coerceIn(0, 1439)
        set(value) = prefs.edit().putInt("quiet_hours_end_min", normalizeMinutesOfDay(value)).apply()

    var isAutoBatterySaverEnabled: Boolean
        get() = prefs.getBoolean("auto_battery_saver_enabled", true)
        set(value) = prefs.edit().putBoolean("auto_battery_saver_enabled", value).apply()

    var autoBatterySaverThreshold: Int
        get() = prefs.getInt("auto_battery_saver_threshold", DEFAULT_AUTO_BATTERY_THRESHOLD).coerceIn(5, 50)
        set(value) = prefs.edit().putInt("auto_battery_saver_threshold", value.coerceIn(5, 50)).apply()

    var isAmsEnabled: Boolean
        get() = prefs.getBoolean("ams_enabled", true)
        set(value) = prefs.edit().putBoolean("ams_enabled", value).apply()

    fun isQuietHoursActiveNow(calendar: Calendar = Calendar.getInstance()): Boolean {
        if (!isQuietHoursEnabled) return false
        val nowMinutes = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        return isWithinQuietHours(nowMinutes, quietHoursStartMinutes, quietHoursEndMinutes)
    }
}

package com.wearos.ancsbridge.ancs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants

/**
 * Maps iOS app bundle IDs to bundled drawable icons and brand colors.
 * Provides High-Res / Full Color Bitmaps for Wear OS notification LargeIcon.
 */
object AppIconMapper {

    // Map of iOS bundle IDs to drawable resource IDs
    private val appIconMap = mapOf(
        // Apple Apps
        "com.apple.MobileSMS" to R.drawable.ic_messages,
        "com.apple.mobilephone" to R.drawable.ic_phone,
        "com.apple.mobilemail" to R.drawable.ic_email,
        "com.apple.mobilecal" to R.drawable.ic_calendar,
        "com.apple.facetime" to R.drawable.ic_phone,
        "com.apple.reminders" to R.drawable.ic_schedule,
        "com.apple.news" to R.drawable.ic_news,
        "com.apple.mobilenotes" to R.drawable.ic_notes,
        "com.apple.Health" to R.drawable.ic_health,
        "com.apple.Fitness" to R.drawable.ic_fitness,
        "com.apple.weather" to R.drawable.ic_notification_default,
        "com.apple.Maps" to R.drawable.ic_location,
        "com.apple.Music" to R.drawable.ic_music,
        "com.apple.stocks" to R.drawable.ic_stocks,
        "com.apple.camera" to R.drawable.ic_camera,
        "com.apple.Passbook" to R.drawable.ic_wallet,
        "com.apple.Preferences" to R.drawable.ic_settings,
        "com.apple.mobiletimer" to R.drawable.ic_schedule,
        "com.apple.podcasts" to R.drawable.ic_podcast,
        "com.apple.findmy" to R.drawable.ic_location,
        "com.apple.Photos" to R.drawable.ic_camera,
        "com.apple.TestFlight" to R.drawable.ic_notification_default,
        "com.apple.AppStore" to R.drawable.ic_shopping,
        "com.apple.Passwords" to R.drawable.ic_vpn,
        "com.apple.Home" to R.drawable.ic_notification_default,

        // Messaging
        "net.whatsapp.WhatsApp" to R.drawable.ic_whatsapp,
        "net.whatsapp.WhatsAppSMB" to R.drawable.ic_whatsapp,
        "org.telegram.Telegram" to R.drawable.ic_telegram,
        "ph.telegra.Telegraph" to R.drawable.ic_telegram,
        "com.facebook.Messenger" to R.drawable.ic_messenger,
        "org.whispersystems.signal" to R.drawable.ic_signal,
        "com.slack.Slack" to R.drawable.ic_slack,
        "com.hammerandchisel.discord" to R.drawable.ic_discord,

        // Social
        "com.atebits.Tweetie2" to R.drawable.ic_social,
        "com.burbn.instagram" to R.drawable.ic_instagram,
        "com.facebook.Facebook" to R.drawable.ic_social,
        "com.linkedin.LinkedIn" to R.drawable.ic_social,
        "com.zhiliaoapp.musically" to R.drawable.ic_social,
        "com.toyopagroup.picaboo" to R.drawable.ic_social,
        "com.burbn.barcelona" to R.drawable.ic_threads,
        "com.reddit.Reddit" to R.drawable.ic_social,

        // Email & Productivity
        "com.google.Gmail" to R.drawable.ic_gmail,
        "com.microsoft.Office.Outlook" to R.drawable.ic_email,
        "com.google.calendar" to R.drawable.ic_calendar,
        "notion.id" to R.drawable.ic_notes,
        "com.grammarly.keyboard" to R.drawable.ic_notification_default,

        // Google Apps
        "com.google.GoogleMobile" to R.drawable.ic_browser,
        "com.google.Maps" to R.drawable.ic_location,
        "com.google.Drive" to R.drawable.ic_business,
        "com.google.Photos" to R.drawable.ic_camera,
        "com.google.photos" to R.drawable.ic_camera,
        "com.google.Home" to R.drawable.ic_notification_default,
        "com.google.chrome.ios" to R.drawable.ic_browser,
        "com.google.ios.youtube" to R.drawable.ic_youtube,

        // Entertainment & Media
        "com.spotify.client" to R.drawable.ic_music,
        "com.shazam.Shazam" to R.drawable.ic_music,

        // Ride-sharing & Delivery
        "com.ubercab.UberClient" to R.drawable.ic_rideshare,
        "com.ubercab.UberEats" to R.drawable.ic_rideshare,

        // Finance & Banking
        "au.com.westpac.ConsultWPC" to R.drawable.ic_wallet,
        "au.com.westpac.banking" to R.drawable.ic_wallet,
        "com.stake.stake" to R.drawable.ic_stocks,
        "au.com.hellostake" to R.drawable.ic_stocks,
        "com.afterpay.afterpay-consumer" to R.drawable.ic_shopping,

        // Health & Fitness
        "com.anytimefitness.club" to R.drawable.ic_fitness,
        "com.anytimefitness.atfmobile" to R.drawable.ic_fitness,
        "au.com.hotdoc.app" to R.drawable.ic_health,
        "com.hotdoc.patient" to R.drawable.ic_health,

        // Telecom
        "com.jio.myjio" to R.drawable.ic_phone,
        "com.ril.ajio" to R.drawable.ic_phone,

        // Shopping & Services
        "au.com.auspost" to R.drawable.ic_shopping,
        "com.auspost.MyPost" to R.drawable.ic_shopping,

        // Smart Home
        "com.philips.hue.gen4" to R.drawable.ic_notification_default,
        "com.signify.hue.blue" to R.drawable.ic_notification_default,

        // Gaming
        "com.microsoft.smartglass" to R.drawable.ic_gaming,
        "com.microsoft.xboxapp" to R.drawable.ic_gaming,

        // VPN
        "com.surfshark.vpnclient" to R.drawable.ic_vpn,

        // Other
        "com.producthunt.ProductHuntApp" to R.drawable.ic_social,
        "com.github.stormcrow" to R.drawable.ic_notification_default,
    )

    // Vibrant Brand Colors (Hex)
    private val appBrandColorMap = mapOf(
        "net.whatsapp.WhatsApp" to Color.parseColor("#25D366"),
        "net.whatsapp.WhatsAppSMB" to Color.parseColor("#25D366"),
        "com.apple.MobileSMS" to Color.parseColor("#34C759"),
        "com.apple.mobilephone" to Color.parseColor("#34C759"),
        "com.apple.facetime" to Color.parseColor("#34C759"),
        "com.apple.mobilemail" to Color.parseColor("#007AFF"),
        "com.google.Gmail" to Color.parseColor("#EA4335"),
        "com.microsoft.Office.Outlook" to Color.parseColor("#0078D4"),
        "org.telegram.Telegram" to Color.parseColor("#24A1DE"),
        "ph.telegra.Telegraph" to Color.parseColor("#24A1DE"),
        "org.whispersystems.signal" to Color.parseColor("#3A76F0"),
        "com.facebook.Messenger" to Color.parseColor("#0084FF"),
        "com.burbn.instagram" to Color.parseColor("#E1306C"),
        "com.burbn.barcelona" to Color.parseColor("#000000"),
        "com.slack.Slack" to Color.parseColor("#4A154B"),
        "com.hammerandchisel.discord" to Color.parseColor("#5865F2"),
        "com.atebits.Tweetie2" to Color.parseColor("#1DA1F2"),
        "com.spotify.client" to Color.parseColor("#1DB954"),
        "com.google.ios.youtube" to Color.parseColor("#FF0000"),
        "com.apple.mobilecal" to Color.parseColor("#FF3B30"),
        "com.google.calendar" to Color.parseColor("#4285F4"),
        "com.apple.reminders" to Color.parseColor("#FF9500"),
        "com.apple.mobilenotes" to Color.parseColor("#F5A623"),
        "com.apple.Health" to Color.parseColor("#FF2D55"),
        "com.apple.Fitness" to Color.parseColor("#BAFF00")
    )

    // Category-based fallback icons
    private val categoryIconMap = mapOf(
        AncsConstants.CATEGORY_INCOMING_CALL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_MISSED_CALL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_VOICEMAIL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_SOCIAL to R.drawable.ic_social,
        AncsConstants.CATEGORY_SCHEDULE to R.drawable.ic_schedule,
        AncsConstants.CATEGORY_EMAIL to R.drawable.ic_email,
        AncsConstants.CATEGORY_NEWS to R.drawable.ic_news,
        AncsConstants.CATEGORY_HEALTH_FITNESS to R.drawable.ic_health,
        AncsConstants.CATEGORY_BUSINESS_FINANCE to R.drawable.ic_business,
        AncsConstants.CATEGORY_LOCATION to R.drawable.ic_location,
        AncsConstants.CATEGORY_ENTERTAINMENT to R.drawable.ic_entertainment,
    )

    private val categoryColorMap = mapOf(
        AncsConstants.CATEGORY_INCOMING_CALL to Color.parseColor("#34C759"),
        AncsConstants.CATEGORY_MISSED_CALL to Color.parseColor("#FF3B30"),
        AncsConstants.CATEGORY_SOCIAL to Color.parseColor("#5856D6"),
        AncsConstants.CATEGORY_SCHEDULE to Color.parseColor("#FF9500"),
        AncsConstants.CATEGORY_EMAIL to Color.parseColor("#007AFF"),
        AncsConstants.CATEGORY_HEALTH_FITNESS to Color.parseColor("#FF2D55")
    )

    fun getIconResId(appIdentifier: String, categoryId: Int): Int {
        return appIconMap[appIdentifier]
            ?: categoryIconMap[categoryId]
            ?: R.drawable.ic_notification_default
    }

    fun getBrandColor(appIdentifier: String, categoryId: Int): Int {
        return appBrandColorMap[appIdentifier]
            ?: categoryColorMap[categoryId]
            ?: Color.parseColor("#5A6578")
    }

    fun getIcon(context: Context, appIdentifier: String, categoryId: Int): Icon {
        return Icon.createWithResource(context, getIconResId(appIdentifier, categoryId))
    }

    /**
     * Creates a crisp, full-color circular bitmap of the app icon
     * for use in NotificationCompat.Builder.setLargeIcon().
     */
    fun createColoredLargeIconBitmap(
        context: Context,
        appIdentifier: String,
        categoryId: Int,
        sizePx: Int = 128
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val brandColor = getBrandColor(appIdentifier, categoryId)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = brandColor
            style = Paint.Style.FILL
        }

        // Circular background filled with authentic brand color
        val radius = sizePx / 2f
        canvas.drawCircle(radius, radius, radius, paint)

        // Draw centered icon with padding
        val iconResId = getIconResId(appIdentifier, categoryId)
        val drawable = ContextCompat.getDrawable(context, iconResId)
        if (drawable != null) {
            val padding = (sizePx * 0.22f).toInt()
            drawable.setBounds(padding, padding, sizePx - padding, sizePx - padding)
            drawable.setTint(Color.WHITE)
            drawable.draw(canvas)
        }

        return bitmap
    }
}

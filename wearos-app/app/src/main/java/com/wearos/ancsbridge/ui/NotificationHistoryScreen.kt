package com.wearos.ancsbridge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.Text
import com.wearos.ancsbridge.ancs.AppIconManager
import com.wearos.ancsbridge.ancs.AvatarManager
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.data.AppDatabase
import com.wearos.ancsbridge.data.NotificationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Metadata descriptor for each Application Notification Shade.
 */
data class AppShadeInfo(
    val appId: String,
    val displayName: String,
    val shortName: String,
    val primaryColor: Color,
    val gradientColors: List<Color>,
    val badgeColor: Color,
    val notifications: List<NotificationEntity>
)

enum class BezelMode {
    SWITCH_APP,     // Bezel switches between application shades (WhatsApp -> IG -> etc)
    SCROLL_MESSAGES // Bezel scrolls the message list within active shade
}

@Composable
fun NotificationHistoryScreen(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val database = remember { AppDatabase.getInstance(context) }
    val notificationsFlow = remember { database.notificationDao().getRecentNotificationsFlow(60) }
    val allNotifications by notificationsFlow.collectAsState(initial = emptyList())

    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }

    var selectedShadeIndex by remember { mutableIntStateOf(0) }
    var bezelMode by remember { mutableStateOf(BezelMode.SWITCH_APP) }
    var accumulatedRotaryDelta by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {}
    }

    // Group notifications into distinct App Shades
    val shades = remember(allNotifications) {
        buildAppShades(allNotifications)
    }

    // Ensure index remains in bounds
    val safeIndex = selectedShadeIndex.coerceIn(0, (shades.size - 1).coerceAtLeast(0))
    val currentShade = shades.getOrNull(safeIndex)

    val animatedPrimaryColor by animateColorAsState(
        targetValue = currentShade?.primaryColor ?: Color(0xFF60A5FA),
        animationSpec = tween(300),
        label = "shadeColor"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onRotaryScrollEvent { event ->
                if (bezelMode == BezelMode.SWITCH_APP && shades.size > 1) {
                    accumulatedRotaryDelta += event.verticalScrollPixels
                    val threshold = 36f // 1 notch click of Galaxy Watch 6 bezel
                    if (accumulatedRotaryDelta >= threshold) {
                        if (selectedShadeIndex < shades.size - 1) {
                            selectedShadeIndex++
                            HapticManager.playBezelTick(context)
                        } else {
                            selectedShadeIndex = 0 // Wrap around
                            HapticManager.playBezelTick(context)
                        }
                        accumulatedRotaryDelta = 0f
                        true
                    } else if (accumulatedRotaryDelta <= -threshold) {
                        if (selectedShadeIndex > 0) {
                            selectedShadeIndex--
                            HapticManager.playBezelTick(context)
                        } else {
                            selectedShadeIndex = shades.size - 1 // Wrap around
                            HapticManager.playBezelTick(context)
                        }
                        accumulatedRotaryDelta = 0f
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            }
            .then(
                if (bezelMode == BezelMode.SCROLL_MESSAGES) {
                    Modifier.rotaryScrollable(
                        behavior = RotaryScrollableDefaults.behavior(scrollableState = listState),
                        focusRequester = focusRequester
                    )
                } else Modifier
            )
            .focusRequester(focusRequester)
            .focusable()
    ) {
        ScalingLazyColumn(
            state = listState,
            autoCentering = AutoCenteringParams(itemIndex = 1),
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. Header with Shade Title & Bezel Mode Switcher
            item(key = "hdr") {
                ListHeader {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.Layers,
                            contentDescription = null,
                            tint = animatedPrimaryColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            currentShade?.displayName ?: "Shade Notifikasi",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = animatedPrimaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 2. Bezel Mode Switcher Button
            item(key = "bezel_mode_btn") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        bezelMode = if (bezelMode == BezelMode.SWITCH_APP) {
                            BezelMode.SCROLL_MESSAGES
                        } else {
                            BezelMode.SWITCH_APP
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (bezelMode == BezelMode.SWITCH_APP) Color(0xFF1E293B) else Color(0xFF0F2B48)
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            if (bezelMode == BezelMode.SWITCH_APP) Icons.Rounded.SwapVert else Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = if (bezelMode == BezelMode.SWITCH_APP) Color(0xFFFBBF24) else Color(0xFF60A5FA),
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            if (bezelMode == BezelMode.SWITCH_APP) "Bezel: Ganti App 🔄" else "Bezel: Scroll List 📜",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (bezelMode == BezelMode.SWITCH_APP) Color(0xFFFDE68A) else Color(0xFF93C5FD)
                        )
                    }
                }
            }

            // 3. App Shade Carousel Pill Strip
            if (shades.size > 1) {
                item(key = "app_pills") {
                    val pillScrollState = rememberScrollState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .horizontalScroll(pillScrollState),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        shades.forEachIndexed { index, shade ->
                            val isSelected = index == safeIndex
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 3.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isSelected) shade.primaryColor.copy(alpha = 0.25f)
                                        else Color(0xFF1E293B)
                                    )
                                    .border(
                                        width = if (isSelected) 1.5.dp else 0.5.dp,
                                        color = if (isSelected) shade.primaryColor else Color(0xFF334155),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        HapticManager.playBezelTick(context)
                                        selectedShadeIndex = index
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        shade.shortName,
                                        fontSize = 10.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) Color.White else Color(0xFF94A3B8)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .background(shade.primaryColor, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            shade.notifications.size.toString(),
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.Black
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Notifications inside Current Shade
            if (currentShade == null || currentShade.notifications.isEmpty()) {
                item(key = "empty_shade") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .background(Color(0xFF1E293B), RoundedCornerShape(14.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            "Belum ada pesan dari ${currentShade?.displayName ?: "aplikasi ini"}",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(currentShade.notifications, key = { it.id }) { item ->
                    AppShadeNotificationCard(
                        item = item,
                        primaryColor = currentShade.primaryColor,
                        gradient = currentShade.gradientColors
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                // Action to clear notifications for this specific app
                item(key = "clear_app_btn") {
                    Button(
                        onClick = {
                            HapticManager.playSuccess(context)
                            scope.launch(Dispatchers.IO) {
                                if (currentShade.appId == "all") {
                                    database.notificationDao().clearAll()
                                } else {
                                    database.notificationDao().deleteByApp(currentShade.appId)
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF451A1A))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = null,
                                tint = Color(0xFFFCA5A5),
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (currentShade.appId == "all") "Hapus Semua Notifikasi" else "Bersihkan ${currentShade.displayName}",
                                fontSize = 10.sp,
                                color = Color(0xFFFCA5A5)
                            )
                        }
                    }
                }
            }

            item(key = "sp_back") { Spacer(modifier = Modifier.height(4.dp)) }

            item(key = "back_btn") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Kembali", fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

/**
 * Modern notification card styled specifically for each Application Shade.
 * Displays the contact avatar with app branding.
 */
@Composable
fun AppShadeNotificationCard(
    item: NotificationEntity,
    primaryColor: Color,
    gradient: List<Color>
) {
    val context = LocalContext.current
    var isExpanded by remember { mutableStateOf(false) }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val timeStr = remember(item.timestamp) { timeFormat.format(Date(item.timestamp)) }

    // Load custom profile avatar for this contact if available
    val avatarBitmap = remember(item.appIdentifier, item.title) {
        AvatarManager.getAvatar(context, item.appIdentifier, item.title, null, item.categoryId)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        gradient.getOrElse(0) { Color(0xFF1E293B) },
                        gradient.getOrElse(1) { Color(0xFF0F172A) }
                    )
                )
            )
            .border(
                width = 1.dp,
                color = primaryColor.copy(alpha = 0.35f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable {
                HapticManager.playBezelTick(context)
                isExpanded = !isExpanded
            }
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
            .padding(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Profile photo / Avatar
            Image(
                bitmap = avatarBitmap.asImageBitmap(),
                contentDescription = item.title,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
            )

            Spacer(modifier = Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title.ifBlank { item.appDisplayName },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.appDisplayName.ifBlank { item.appIdentifier.substringAfterLast('.') },
                    fontSize = 9.sp,
                    color = primaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            Text(
                text = timeStr,
                fontSize = 9.sp,
                color = Color(0xFF94A3B8)
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = item.message,
            fontSize = 10.sp,
            color = Color(0xFFE2E8F0),
            maxLines = if (isExpanded) 12 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp)
        )
    }
}

/**
 * Builds separate Application Shades from notifications.
 */
fun buildAppShades(notifications: List<NotificationEntity>): List<AppShadeInfo> {
    if (notifications.isEmpty()) {
        return listOf(
            AppShadeInfo(
                appId = "all",
                displayName = "Semua Notifikasi",
                shortName = "Semua",
                primaryColor = Color(0xFF60A5FA),
                gradientColors = listOf(Color(0xFF0F172A), Color(0xFF1E293B)),
                badgeColor = Color(0xFF3B82F6),
                notifications = emptyList()
            )
        )
    }

    // Group by normalized app name
    val grouped = notifications.groupBy { notif ->
        val id = notif.appIdentifier.lowercase()
        when {
            id.contains("whatsapp") -> "whatsapp"
            id.contains("instagram") -> "instagram"
            id.contains("telegram") -> "telegram"
            id.contains("mobilesms") || id.contains("imessage") -> "imessage"
            id.contains("mail") || id.contains("gmail") || id.contains("outlook") -> "email"
            id.contains("bca") || id.contains("mandiri") || id.contains("bri") || id.contains("bank") -> "bank"
            id.contains("tokopedia") || id.contains("shopee") -> "shop"
            else -> notif.appIdentifier
        }
    }

    val result = mutableListOf<AppShadeInfo>()

    // 1. "Semua" Shade (Master overview)
    result.add(
        AppShadeInfo(
            appId = "all",
            displayName = "Semua Notifikasi",
            shortName = "Semua",
            primaryColor = Color(0xFF60A5FA),
            gradientColors = listOf(Color(0xFF0F172A), Color(0xFF1E293B)),
            badgeColor = Color(0xFF3B82F6),
            notifications = notifications
        )
    )

    // 2. Individual App Shades
    grouped.forEach { (key, notifs) ->
        val sample = notifs.first()
        val appId = sample.appIdentifier
        val meta = resolveShadeMetadata(appId, sample.appDisplayName)
        result.add(
            AppShadeInfo(
                appId = appId,
                displayName = meta.displayName,
                shortName = meta.shortName,
                primaryColor = meta.primaryColor,
                gradientColors = meta.gradientColors,
                badgeColor = meta.primaryColor,
                notifications = notifs
            )
        )
    }

    return result
}

data class ShadeMetadata(
    val primaryColor: Color,
    val gradientColors: List<Color>,
    val displayName: String,
    val shortName: String
)

fun resolveShadeMetadata(appId: String, appName: String): ShadeMetadata {
    val id = appId.lowercase()
    val name = appName.lowercase()
    return when {
        id.contains("whatsapp") -> ShadeMetadata(
            primaryColor = Color(0xFF25D366),
            gradientColors = listOf(Color(0xFF062316), Color(0xFF0F3822)),
            displayName = "WhatsApp",
            shortName = "WA"
        )
        id.contains("instagram") || name.contains("instagram") -> ShadeMetadata(
            primaryColor = Color(0xFFE1306C),
            gradientColors = listOf(Color(0xFF260824), Color(0xFF3B0B34)),
            displayName = "Instagram",
            shortName = "IG"
        )
        id.contains("telegram") || name.contains("telegram") -> ShadeMetadata(
            primaryColor = Color(0xFF229ED9),
            gradientColors = listOf(Color(0xFF081E2E), Color(0xFF0D334D)),
            displayName = "Telegram",
            shortName = "TG"
        )
        id.contains("mobilesms") || id.contains("imessage") || name.contains("pesan") -> ShadeMetadata(
            primaryColor = Color(0xFF007AFF),
            gradientColors = listOf(Color(0xFF081A36), Color(0xFF0D2A57)),
            displayName = "iMessage / SMS",
            shortName = "SMS"
        )
        id.contains("mail") || id.contains("gmail") || id.contains("outlook") -> ShadeMetadata(
            primaryColor = Color(0xFFEA4335),
            gradientColors = listOf(Color(0xFF2E0A0A), Color(0xFF4A1212)),
            displayName = "Email",
            shortName = "Mail"
        )
        id.contains("bca") || id.contains("mandiri") || id.contains("bri") || id.contains("bank") || id.contains("jago") -> ShadeMetadata(
            primaryColor = Color(0xFF3B82F6),
            gradientColors = listOf(Color(0xFF0A1C36), Color(0xFF122E5C)),
            displayName = appName.ifBlank { "Finansial" },
            shortName = "Bank"
        )
        id.contains("tokopedia") || id.contains("shopee") || id.contains("tiktok") -> ShadeMetadata(
            primaryColor = Color(0xFFF59E0B),
            gradientColors = listOf(Color(0xFF2B1D04), Color(0xFF452E07)),
            displayName = appName.ifBlank { "Belanja" },
            shortName = "Shop"
        )
        else -> ShadeMetadata(
            primaryColor = Color(0xFF60A5FA),
            gradientColors = listOf(Color(0xFF0F172A), Color(0xFF1E293B)),
            displayName = appName.ifBlank { appId.substringAfterLast(".").replaceFirstChar { it.uppercase() } },
            shortName = appName.take(4).ifBlank { "App" }
        )
    }
}

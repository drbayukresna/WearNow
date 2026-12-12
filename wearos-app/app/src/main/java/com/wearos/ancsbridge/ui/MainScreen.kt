package com.wearos.ancsbridge.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.platform.LocalContext
import com.wearos.ancsbridge.ams.MediaState
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.ota.OtaUpdateState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.Text
import com.wearos.ancsbridge.health.HealthRecord
import com.wearos.ancsbridge.model.AppFilterManager
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.viewmodel.MainViewModel

enum class MainScreenState {
    HOME,
    PAIR,
    WEB_CONTROLLER,
    HISTORY,
    WHATSAPP,
    OTA_UPDATE
}

@SuppressLint("MissingPermission")
@Composable
fun MainScreen(viewModel: MainViewModel) {
    var currentScreen by remember { mutableStateOf(MainScreenState.HOME) }

    when (currentScreen) {
        MainScreenState.PAIR -> {
            PairNewDeviceScreen(
                viewModel = viewModel,
                onDismiss = { currentScreen = MainScreenState.HOME }
            )
        }
        MainScreenState.WEB_CONTROLLER -> {
            QrCodeScreen(
                viewModel = viewModel,
                onDismiss = { currentScreen = MainScreenState.HOME }
            )
        }
        MainScreenState.HISTORY -> {
            NotificationHistoryScreen(
                onDismiss = { currentScreen = MainScreenState.HOME }
            )
        }
        MainScreenState.WHATSAPP -> {
            LinkWhatsAppScreen(
                viewModel = viewModel,
                onDismiss = { currentScreen = MainScreenState.HOME }
            )
        }
        MainScreenState.OTA_UPDATE -> {
            OtaUpdateScreen(
                viewModel = viewModel,
                onDismiss = { currentScreen = MainScreenState.HOME }
            )
        }
        MainScreenState.HOME -> {
            HomeScreen(
                viewModel = viewModel,
                onPairNewDevice = { currentScreen = MainScreenState.PAIR },
                onOpenWebController = { currentScreen = MainScreenState.WEB_CONTROLLER },
                onOpenHistory = { currentScreen = MainScreenState.HISTORY },
                onOpenWhatsApp = { currentScreen = MainScreenState.WHATSAPP },
                onOpenOtaUpdate = { currentScreen = MainScreenState.OTA_UPDATE }
            )
        }
    }
}

/**
 * Isolated Pulsing Heart Icon using GPU graphicsLayer.
 * Never causes parent recompositions when animated.
 */
@Composable
fun PulsingHeartIcon(isMeasuring: Boolean) {
    if (isMeasuring) {
        val infiniteTransition = rememberInfiniteTransition(label = "pulse")
        val scale by infiniteTransition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.30f,
            animationSpec = infiniteRepeatable(
                animation = tween(650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "scale"
        )
        Icon(
            Icons.Rounded.Favorite,
            contentDescription = null,
            tint = Color(0xFFEF4444),
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
        )
    } else {
        Icon(
            Icons.Rounded.Favorite,
            contentDescription = null,
            tint = Color(0xFFEF4444),
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
fun ConnectionInfoCard(
    deviceName: String,
    batteryLevel: Int?,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(Color(0xFF1E293B), RoundedCornerShape(16.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = Color(0xFF10B981),
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                "Connected",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
        }
        Text(
            "$deviceName • BLE ANCS",
            fontSize = 11.sp,
            color = Color(0xFF94A3B8),
            modifier = Modifier.padding(top = 2.dp)
        )
        if (batteryLevel != null) {
            Text(
                "iPhone Battery: $batteryLevel%",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF10B981),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
fun VitalsOnDemandCard(
    healthRecord: HealthRecord,
    isMeasuring: Boolean,
    countdown: Int,
    onMeasureClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(Color(0xFF1E293B), RoundedCornerShape(16.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingHeartIcon(isMeasuring = isMeasuring)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (healthRecord.heartRateBpm > 0) "${healthRecord.heartRateBpm} BPM" else "-- BPM",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        Text(
            text = if (isMeasuring) "Mengukur... (${countdown}s)" else healthRecord.heartRateZone,
            fontSize = 11.sp,
            color = if (isMeasuring) Color(0xFF60A5FA) else Color(0xFF94A3B8),
            modifier = Modifier.padding(top = 2.dp)
        )

        Spacer(modifier = Modifier.height(6.dp))

        Button(
            onClick = onMeasureClick,
            enabled = !isMeasuring,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(32.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isMeasuring) Color(0xFF334155) else Color(0xFFEF4444)
            )
        ) {
            Text(
                text = if (isMeasuring) "Mengukur..." else "Ukur BPM (15s)",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun MediaControlCard(
    media: MediaState,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(Color(0xFF1E293B), RoundedCornerShape(16.dp))
            .padding(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color(0xFFF43F5E),
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                media.appName.ifBlank { "Apple Music" },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
        }

        if (media.title.isNotBlank()) {
            Text(
                text = media.title,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        if (media.artist.isNotBlank()) {
            Text(
                text = media.artist,
                fontSize = 11.sp,
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 1.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    onPrev()
                },
                modifier = Modifier.size(34.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
            ) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = "Prev", modifier = Modifier.size(16.dp))
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    onTogglePlay()
                },
                modifier = Modifier.size(38.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (media.isPlaying) Color(0xFFF43F5E) else Color(0xFF10B981)
                )
            ) {
                Icon(
                    if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "Play/Pause",
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    onNext()
                },
                modifier = Modifier.size(34.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "Next", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onPairNewDevice: () -> Unit,
    onOpenWebController: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenWhatsApp: () -> Unit,
    onOpenOtaUpdate: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val connectionState by viewModel.connectionState.collectAsState()
    val batteryLevel by viewModel.iphoneBatteryLevel.collectAsState()
    val healthRecord by viewModel.healthRecord.collectAsState()
    val isMeasuringVitals by viewModel.isMeasuringVitals.collectAsState()
    val vitalsCountdown by viewModel.vitalsCountdown.collectAsState()
    val isWebServerRunning by viewModel.isWebServerRunning.collectAsState()
    val mediaState by viewModel.mediaState.collectAsState()
    val isWaConnected by viewModel.isWaConnected.collectAsState()
    val otaState by viewModel.otaState.collectAsState()
    val hasOtaUpdate = otaState is OtaUpdateState.UpdateAvailable
    var filterEnabled by remember { mutableStateOf(viewModel.appFilterManager.isFilterEnabled) }
    var wakeScreenEnabled by remember { mutableStateOf(viewModel.appFilterManager.isWakeScreenEnabled) }
    var batterySaverEnabled by remember { mutableStateOf(viewModel.appFilterManager.isBatterySaverEnabled) }
    var quietHoursEnabled by remember { mutableStateOf(viewModel.appFilterManager.isQuietHoursEnabled) }

    var overlaySettingsUnavailable by remember { mutableStateOf(false) }

    fun needsAppleWatchSpecialAccess(): Boolean {
        if (Settings.canDrawOverlays(context)) return false
        if (!overlaySettingsUnavailable) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(NotificationManager::class.java)
            return nm?.canUseFullScreenIntent() == false
        }
        return false
    }

    var needsOverlayPermission by remember { mutableStateOf(needsAppleWatchSpecialAccess()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                needsOverlayPermission = needsAppleWatchSpecialAccess()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestAppleWatchOverlayAccess() {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!Settings.canDrawOverlays(context) && !overlaySettingsUnavailable) {
            val launchedOverlay = runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri))
            }.isSuccess
            if (launchedOverlay) return
            overlaySettingsUnavailable = true
            needsOverlayPermission = needsAppleWatchSpecialAccess()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && nm?.canUseFullScreenIntent() == false) {
            val launchedFsi = runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
            }.isSuccess
            if (launchedFsi) return
        }
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        }
    }

    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }

    // Auto-focus physical rotating bezel for Samsung Galaxy Watch 6 Classic
    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {}
    }

    ScalingLazyColumn(
        state = listState,
        autoCentering = AutoCenteringParams(itemIndex = 1),
        modifier = Modifier
            .fillMaxSize()
            .rotaryScrollable(
                behavior = RotaryScrollableDefaults.behavior(scrollableState = listState),
                focusRequester = focusRequester
            )
            .focusRequester(focusRequester)
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item(key = "hdr") {
            ListHeader {
                Text(
                    "WearNow",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF60A5FA)
                )
            }
        }

        if (needsOverlayPermission) {
            item(key = "overlay_perm_card") {
                Button(
                    onClick = { requestAppleWatchOverlayAccess() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D4ED8))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Izin Overlay Apple Watch",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }
            item(key = "sp_perm") { Spacer(modifier = Modifier.height(4.dp)) }
        }

        item(key = "test_aw_btn") {
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    viewModel.sendTestNotification()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF14532D))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Rounded.Notifications,
                        contentDescription = null,
                        tint = Color(0xFF4ADE80),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Test Notif Apple Watch",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFDCFCE7)
                    )
                }
            }
        }

        item(key = "sp_test_aw") { Spacer(modifier = Modifier.height(4.dp)) }

        when (connectionState) {
            is ConnectionState.Connected -> {
                val deviceName = (connectionState as ConnectionState.Connected).deviceName ?: "iPhone"

                // 1. Connection & iPhone Info Card
                item(key = "conn_card") {
                    ConnectionInfoCard(
                        deviceName = deviceName,
                        batteryLevel = batteryLevel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                    )
                }

                if (mediaState.hasActiveMedia) {
                    item(key = "sp_media") { Spacer(modifier = Modifier.height(4.dp)) }
                    item(key = "media_card") {
                        MediaControlCard(
                            media = mediaState,
                            onTogglePlay = { viewModel.togglePlayPause() },
                            onNext = { viewModel.nextTrack() },
                            onPrev = { viewModel.previousTrack() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                        )
                    }
                }

                item(key = "sp1") { Spacer(modifier = Modifier.height(4.dp)) }

                // 2. On-Demand Vitals (ECG & BPM) Card
                item(key = "vitals_card") {
                    VitalsOnDemandCard(
                        healthRecord = healthRecord,
                        isMeasuring = isMeasuringVitals,
                        countdown = vitalsCountdown,
                        onMeasureClick = { viewModel.measureVitals() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                    )
                }

                item(key = "sp2") { Spacer(modifier = Modifier.height(4.dp)) }

                // 3. Standalone WhatsApp Multi-Device Card
                item(key = "wa_card") {
                    Button(
                        onClick = onOpenWhatsApp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isWaConnected) Color(0xFF14532D) else Color(0xFF1E293B)
                        )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.Chat,
                                contentDescription = null,
                                tint = Color(0xFF25D366),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (isWaConnected) "WhatsApp: Terhubung" else "Sinkronisasi Kontak & WA",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isWaConnected) Color(0xFF86EFAC) else Color(0xFFE2E8F0)
                            )
                        }
                    }
                }

                item(key = "sp2_wa") { Spacer(modifier = Modifier.height(4.dp)) }

                // 4. On-Demand Web Controller Card
                item(key = "web_card") {
                    Button(
                        onClick = onOpenWebController,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isWebServerRunning) Color(0xFF10B981) else Color(0xFF2563EB)
                        )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                if (isWebServerRunning) Icons.Rounded.Wifi else Icons.Rounded.QrCode,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (isWebServerRunning) "Web Server (AKTIF)" else "Web Controller (QR)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                item(key = "sp3") { Spacer(modifier = Modifier.height(4.dp)) }

                // 4. Riwayat Notifikasi Card (Notification History Center)
                item(key = "history_card") {
                    Button(
                        onClick = onOpenHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.Layers,
                                contentDescription = null,
                                tint = Color(0xFF60A5FA),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Notification Shades (Bezel)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFE2E8F0)
                            )
                        }
                    }
                }

                item(key = "sp3_sub") { Spacer(modifier = Modifier.height(4.dp)) }

                // 5. Battery Saver Mode Toggle
                item(key = "battery_saver_card") {
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            val newMode = !batterySaverEnabled
                            viewModel.appFilterManager.isBatterySaverEnabled = newMode
                            batterySaverEnabled = newMode
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (batterySaverEnabled) Color(0xFF14532D) else Color(0xFF334155)
                        )
                    ) {
                        Text(
                            if (batterySaverEnabled) "Mode Hemat Baterai: AKTIF" else "Mode Hemat Baterai: NORMAL",
                            fontSize = 11.sp,
                            color = if (batterySaverEnabled) Color(0xFF86EFAC) else Color(0xFFE2E8F0)
                        )
                    }
                }

                item(key = "sp3_qh") { Spacer(modifier = Modifier.height(4.dp)) }

                // 5b. Quiet Hours Toggle
                item(key = "quiet_hours_card") {
                    val quietRange = "${AppFilterManager.formatMinutesAsHhMm(viewModel.appFilterManager.quietHoursStartMinutes)}-${AppFilterManager.formatMinutesAsHhMm(viewModel.appFilterManager.quietHoursEndMinutes)}"
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            val newMode = !quietHoursEnabled
                            viewModel.appFilterManager.isQuietHoursEnabled = newMode
                            quietHoursEnabled = newMode
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (quietHoursEnabled) Color(0xFF312E81) else Color(0xFF334155)
                        )
                    ) {
                        Text(
                            if (quietHoursEnabled) "Jam Tidur: AKTIF ($quietRange)" else "Jam Tidur: NONAKTIF",
                            fontSize = 11.sp,
                            color = if (quietHoursEnabled) Color(0xFFC7D2FE) else Color(0xFFE2E8F0)
                        )
                    }
                }

                item(key = "sp3_bs") { Spacer(modifier = Modifier.height(4.dp)) }

                // 6. Smart Screen Wake Policy
                item(key = "wake_card") {
                    Button(
                        onClick = {
                            val newMode = !wakeScreenEnabled
                            viewModel.appFilterManager.isWakeScreenEnabled = newMode
                            wakeScreenEnabled = newMode
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (wakeScreenEnabled) "Layar: Nyala Saat Pesan" else "Layar: Hemat (Panggilan Saja)",
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                item(key = "sp3_sub2") { Spacer(modifier = Modifier.height(4.dp)) }

                // 6. App Notification Filter Button
                item(key = "filter_card") {
                    Button(
                        onClick = {
                            val newMode = !filterEnabled
                            viewModel.appFilterManager.isFilterEnabled = newMode
                            filterEnabled = newMode
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Text(
                            if (filterEnabled) "Filter: Whitelist Saja" else "Filter: Semua Aplikasi",
                            fontSize = 11.sp
                        )
                    }
                }

                item(key = "sp4") { Spacer(modifier = Modifier.height(4.dp)) }

                // 7. Cloud OTA Update Button
                item(key = "ota_card_conn") {
                    OtaEntryButton(hasUpdate = hasOtaUpdate, onClick = onOpenOtaUpdate)
                }

                item(key = "sp4_ota") { Spacer(modifier = Modifier.height(4.dp)) }

                // 8. Clear Notifications Button
                item(key = "clear_card") {
                    Button(
                        onClick = { viewModel.clearAllNotifications() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Text("Clear Notifications", fontSize = 11.sp)
                    }
                }

                item(key = "sp5") { Spacer(modifier = Modifier.height(4.dp)) }

                // 6. Disconnect Button
                item(key = "disconnect_card") {
                    Button(
                        onClick = { viewModel.disconnect() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D))
                    ) {
                        Text("Disconnect", fontSize = 11.sp, color = Color(0xFFFCA5A5))
                    }
                }
            }

            is ConnectionState.Connecting, is ConnectionState.Bonding -> {
                item(key = "connecting_card") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp))
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            when (connectionState) {
                                is ConnectionState.Connecting -> "Menghubungkan ke iPhone..."
                                is ConnectionState.Bonding -> "Konfirmasi pairing di iPhone..."
                                else -> "Menghubungkan..."
                            },
                            textAlign = TextAlign.Center,
                            fontSize = 13.sp,
                            color = Color(0xFFE2E8F0)
                        )
                    }
                }
            }

            else -> {
                // Disconnected / Idle
                if (viewModel.hasBondedIPhone()) {
                    item(key = "unconnected_card") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                Icons.Rounded.PhoneIphone,
                                contentDescription = null,
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "iPhone tidak terhubung",
                                textAlign = TextAlign.Center,
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }

                    item(key = "reconnect_btn") {
                        Button(
                            onClick = { viewModel.startService() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                        ) {
                            Text("Sambungkan Ulang", fontSize = 12.sp)
                        }
                    }
                } else {
                    item(key = "no_iphone_card") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                Icons.Rounded.PhoneIphone,
                                contentDescription = null,
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(30.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "Belum ada iPhone",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Pasangkan iPhone Anda untuk mulai menerima notifikasi",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                item(key = "sp_idle") { Spacer(modifier = Modifier.height(4.dp)) }

                item(key = "pair_btn") {
                    Button(
                        onClick = onPairNewDevice,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pairing iPhone Baru", fontSize = 12.sp)
                        }
                    }
                }

                item(key = "sp_wa") { Spacer(modifier = Modifier.height(4.dp)) }

                item(key = "wa_btn") {
                    Button(
                        onClick = onOpenWhatsApp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isWaConnected) Color(0xFF14532D) else Color(0xFF1E293B)
                        )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.Chat,
                                contentDescription = null,
                                tint = Color(0xFF25D366),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (isWaConnected) "WhatsApp: Terhubung" else "Sinkronisasi Kontak & WA",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isWaConnected) Color(0xFF86EFAC) else Color(0xFFE2E8F0)
                            )
                        }
                    }
                }

                item(key = "sp_web") { Spacer(modifier = Modifier.height(4.dp)) }

                item(key = "web_btn") {
                    Button(
                        onClick = onOpenWebController,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.QrCode, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Web Controller (QR)", fontSize = 12.sp)
                        }
                    }
                }

                item(key = "sp_ota_idle") { Spacer(modifier = Modifier.height(4.dp)) }

                item(key = "ota_card_idle") {
                    OtaEntryButton(hasUpdate = hasOtaUpdate, onClick = onOpenOtaUpdate)
                }
            }
        }
    }
}

@Composable
private fun OtaEntryButton(
    hasUpdate: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (hasUpdate) Color(0xFF14532D) else Color(0xFF1E293B)
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = if (hasUpdate) Color(0xFF4ADE80) else Color(0xFF60A5FA),
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                if (hasUpdate) "Update Tersedia!" else "Update Cloud (OTA)",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (hasUpdate) Color(0xFFDCFCE7) else Color(0xFFE2E8F0)
            )
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun PairNewDeviceScreen(viewModel: MainViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val connectionState by viewModel.connectionState.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val scanStatus by viewModel.scanStatus.collectAsState()
    val isAdvertising by viewModel.isAdvertising.collectAsState()
    val advertiseStatus by viewModel.advertiseStatus.collectAsState()
    val advertisedName by viewModel.advertisedName.collectAsState()
    val pairQrBitmap by viewModel.pairQrBitmap.collectAsState()

    var hasAdvertisePermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
            } else true
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            results[Manifest.permission.BLUETOOTH_ADVERTISE] == true
        } else true
        hasAdvertisePermission = granted
        if (granted) {
            viewModel.startPairingMode()
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val adv = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
            val conn = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            if (!adv || !conn) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.BLUETOOTH_ADVERTISE,
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                    )
                )
            } else {
                viewModel.startPairingMode()
            }
        } else {
            viewModel.startPairingMode()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopPairingMode()
        }
    }

    if (connectionState is ConnectionState.Connected) {
        onDismiss()
        return
    }

    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item(key = "hdr") {
            ListHeader {
                Text("Pairing Smartwatch", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF60A5FA))
            }
        }

        // Permission Banner if missing
        if (!hasAdvertisePermission) {
            item(key = "permission_banner") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.BLUETOOTH_ADVERTISE,
                                    Manifest.permission.BLUETOOTH_CONNECT,
                                    Manifest.permission.BLUETOOTH_SCAN
                                )
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFDC2626)
                    )
                ) {
                    Text(
                        "Beri Izin Bluetooth Transmit",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
            item(key = "sp_perm") { Spacer(modifier = Modifier.height(4.dp)) }
        }

        // 1. QR Code for iPhone Camera Scan
        item(key = "qr_view") {
            if (pairQrBitmap != null) {
                Box(
                    modifier = Modifier
                        .size(150.dp)
                        .background(Color.White, RoundedCornerShape(14.dp))
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = pairQrBitmap!!.asImageBitmap(),
                        contentDescription = "QR Pairing",
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(150.dp)
                        .background(Color(0xFF1E293B), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
        }

        item(key = "sp_qr") { Spacer(modifier = Modifier.height(4.dp)) }

        // QR Mode Selector (Bluetooth Langsung vs Bonjour Web)
        item(key = "qr_mode_selector") {
            val qrMode by viewModel.pairingQrMode.collectAsState()
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    viewModel.togglePairingQrMode()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (qrMode == MainViewModel.PairingQrMode.BLUETOOTH_DIRECT) Icons.Rounded.PhoneIphone else Icons.Rounded.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = Color(0xFF60A5FA)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (qrMode == MainViewModel.PairingQrMode.BLUETOOTH_DIRECT) "Mode: Bluetooth Langsung" else "Mode: Bonjour Web",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }

        // 2. Smartwatch Identity Badge (Appearance 0x00C2)
        item(key = "identity_badge") {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .background(Color(0xFF1E293B), RoundedCornerShape(12.dp))
                    .padding(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(if (isAdvertising) Color(0xFF10B981) else Color(0xFFEF4444), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        advertisedName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Text(
                    "Terdeteksi: Smartwatch (0x00C2) ⌚",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF60A5FA),
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    advertiseStatus,
                    fontSize = 10.sp,
                    color = Color(0xFF94A3B8),
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }

        item(key = "instruction_text") {
            val qrMode by viewModel.pairingQrMode.collectAsState()
            Text(
                if (qrMode == MainViewModel.PairingQrMode.BLUETOOTH_DIRECT) {
                    "Scan QR dengan Kamera iPhone untuk langsung membuka Pengaturan Bluetooth (Tanpa IP)"
                } else {
                    "Scan QR untuk membuka Web Controller di wearnow.local:8080"
                },
                textAlign = TextAlign.Center,
                fontSize = 10.sp,
                color = Color(0xFFCBD5E1),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // 3. Bluetooth Transmission Control Button (Transmitting Mode)
        item(key = "transmit_toggle") {
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.BLUETOOTH_ADVERTISE,
                                Manifest.permission.BLUETOOTH_CONNECT,
                                Manifest.permission.BLUETOOTH_SCAN
                            )
                        )
                    } else {
                        if (isAdvertising) {
                            viewModel.stopPairingMode()
                        } else {
                            viewModel.startPairingMode()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isAdvertising) Color(0xFF10B981) else Color(0xFF2563EB)
                )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (isAdvertising) Icons.Rounded.CheckCircle else Icons.Rounded.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (isAdvertising) "Transmisi Aktif (Memancar ke iPhone)" else "Mulai Transmisi Bluetooth",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        item(key = "manual_guide_box") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .background(Color(0xFF0F172A), RoundedCornerShape(12.dp))
                    .padding(8.dp)
            ) {
                Text(
                    "Cara Hubungkan di iPhone:",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    "1. Buka Pengaturan > Bluetooth di iPhone\n2. Cari 'Galaxy Watch 6 Classic' (ikon ⌚)\n3. Tap jam tangan lalu pilih 'Pair'",
                    fontSize = 10.sp,
                    color = Color(0xFFCBD5E1),
                    lineHeight = 14.sp
                )
            }
        }

        // 4. Optional Central Scan Button
        item(key = "scan_toggle") {
            Button(
                onClick = {
                    if (isScanning) viewModel.stopScan() else viewModel.scanAndConnect()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isScanning) Color(0xFFEF4444) else Color(0xFF334155)
                )
            ) {
                Text(if (isScanning) "Hentikan Scan Jam" else "Scan iPhone dari Jam (Opsional)", fontSize = 10.sp)
            }
        }

        if (isScanning || scanStatus.isNotEmpty()) {
            item(key = "scan_status") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(6.dp)
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    if (scanStatus.isNotEmpty()) {
                        Text(
                            scanStatus,
                            textAlign = TextAlign.Center,
                            fontSize = 10.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
            }
        }

        item(key = "sp_btn") { Spacer(modifier = Modifier.height(4.dp)) }

        item(key = "back_btn") {
            Button(
                onClick = {
                    viewModel.stopScan()
                    viewModel.stopPairingMode()
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Kembali", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun QrCodeScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val isRunning by viewModel.isWebServerRunning.collectAsState()
    val qrBitmap by viewModel.qrBitmap.collectAsState()
    val serverPin by viewModel.webServerPin.collectAsState()
    val serverUrl = remember(isRunning) { viewModel.getServerUrl() }

    LaunchedEffect(isRunning, serverUrl, serverPin) {
        if (isRunning && serverUrl != null) {
            val qrTarget = if (!serverPin.isNullOrBlank()) "$serverUrl/?pin=$serverPin" else serverUrl
            viewModel.prepareQrCode(qrTarget)
        } else {
            viewModel.prepareQrCode(null)
        }
    }

    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ListHeader {
                Text("Web Controller", fontSize = 14.sp)
            }
        }

        item {
            Button(
                onClick = { viewModel.toggleWebServer() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) Color(0xFFEF4444) else Color(0xFF10B981)
                )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (isRunning) Icons.Rounded.Close else Icons.Rounded.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (isRunning) "Matikan Server Wi-Fi" else "Nyalakan Server Wi-Fi",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (isRunning) {
            if (serverUrl != null && qrBitmap != null) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                }

                item {
                    Box(
                        modifier = Modifier
                            .size(126.dp)
                            .background(Color.White, shape = RoundedCornerShape(10.dp))
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap!!.asImageBitmap(),
                            contentDescription = "QR Code Controller",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                item {
                    Text(
                        text = serverUrl,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF60A5FA),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                if (!serverPin.isNullOrBlank()) {
                    item {
                        Box(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .background(Color(0xFF1E293B), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "PIN: ${serverPin!!.chunked(3).joinToString(" ")}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF86EFAC),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                item {
                    Text(
                        text = "Scan QR untuk login otomatis\n(Wi-Fi sama • Auto-sleep 5m)",
                        fontSize = 10.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            } else {
                item {
                    Text(
                        "Wi-Fi Belum Terhubung di Jam\n(Pengaturan > Koneksi > Wi-Fi)",
                        fontSize = 11.sp,
                        color = Color(0xFFEF4444),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        } else {
            item {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(10.dp)
                ) {
                    Text(
                        "Mode Hemat Daya Aktif",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF10B981)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Server Wi-Fi sedang nonaktif. Nyalakan hanya saat Anda ingin mengakses Web Controller di iPhone.",
                        fontSize = 10.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(6.dp)) }

        item {
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
            ) {
                Text("Kembali", fontSize = 11.sp)
            }
        }
    }
}

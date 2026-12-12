package com.wearos.ancsbridge.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.Text
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.viewmodel.MainViewModel
import com.wearos.ancsbridge.web.QrCodeHelper
import com.wearos.ancsbridge.web.WearWebServer

@Composable
fun LinkWhatsAppScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }

    var showWebQr by remember { mutableStateOf(false) }

    // Lazy load WhatsApp Manager only when screen opens
    LaunchedEffect(Unit) {
        viewModel.ensureWhatsAppInitialized()
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {}
    }

    DisposableEffect(Unit) {
        onDispose {
            if (!com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isPaired.value &&
                !com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isConnected.value
            ) {
                com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.releaseWifiNetwork(context)
            }
        }
    }

    val qrBitmap by viewModel.waQrBitmap.collectAsState()
    val statusText by viewModel.waStatusText.collectAsState()
    val isConnected by viewModel.isWaConnected.collectAsState()
    val isPaired by viewModel.isWaPaired.collectAsState()
    val isOnline by viewModel.isWaOnline.collectAsState()
    val accountJid by viewModel.waAccountJid.collectAsState()

    // Cache ImageBitmap conversion to prevent GC churn during rotary scroll
    val currentBmp = qrBitmap
    val cachedImageBmp = remember(currentBmp) { currentBmp?.asImageBitmap() }

    // Generate Web Controller URL & QR
    val serverUrl = remember { WearWebServer.getServerUrl() ?: "http://wearnow.local:8080" }
    val webQrBitmap = remember(serverUrl) {
        runCatching { QrCodeHelper.generateQrBitmap(serverUrl, 200).asImageBitmap() }.getOrNull()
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Chat,
                        contentDescription = null,
                        tint = Color(0xFF25D366),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Sinkronisasi Kontak & WA",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF25D366)
                    )
                }
            }
        }

        if (showWebQr) {
            // Screen state: Showing Web Controller QR Code for iPhone
            if (webQrBitmap != null) {
                item(key = "web_qr_box") {
                    Box(
                        modifier = Modifier
                            .size(130.dp)
                            .background(Color.White, shape = RoundedCornerShape(12.dp))
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = webQrBitmap,
                            contentDescription = "Web Controller QR",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            item(key = "web_qr_text") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    Text(
                        "Pindai dengan Kamera iPhone:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF60A5FA),
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        serverUrl,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "Untuk 1-Tap Shortcut (Opsi C) atau WhatsApp Web Sync (Opsi A)",
                        fontSize = 9.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center
                    )
                }
            }

            item(key = "close_web_qr_btn") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        showWebQr = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Text("Tutup QR Web", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (isConnected) {
            // Screen state: WhatsApp Connected
            item(key = "connected_card") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .background(Color(0xFF1E293B), RoundedCornerShape(14.dp))
                        .padding(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Akun WhatsApp Aktif",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF10B981)
                        )
                    }

                    if (!accountJid.isNullOrBlank()) {
                        Text(
                            text = accountJid!!.substringBefore('@'),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    Text(
                        text = "Sinkronisasi foto kontak & notifikasi aktif di jam tangan.",
                        fontSize = 10.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            item(key = "sp_logout") { Spacer(modifier = Modifier.height(6.dp)) }

            item(key = "logout_btn") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        viewModel.logoutWhatsApp()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D))
                ) {
                    Text("Putuskan Akun (Logout)", fontSize = 11.sp, color = Color(0xFFFCA5A5))
                }
            }
        } else {
            // Screen state: Not Connected

            // Option 1: Web Controller (Option A & C)
            item(key = "web_controller_card") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .background(Color(0xFF1E293B), RoundedCornerShape(14.dp))
                        .padding(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Smartphone,
                            contentDescription = null,
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Buka di iPhone / PC",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF60A5FA)
                        )
                    }
                    Text(
                        "Kelola sinkronisasi kontak 1-Tap (Opsi C) atau WhatsApp Web Sync (Opsi A) via browser.",
                        fontSize = 10.sp,
                        color = Color(0xFFCBD5E1),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            item(key = "sp_open_web") { Spacer(modifier = Modifier.height(4.dp)) }

            item(key = "open_web_btn") {
                Button(
                    onClick = {
                        HapticManager.playBezelTick(context)
                        showWebQr = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.QrCode, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Buka Web Controller di iPhone", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            item(key = "sp_divider") { Spacer(modifier = Modifier.height(8.dp)) }

            // Option 2: Standalone QR on Watch (if user wants to view QR directly on watch)
            if (cachedImageBmp != null) {
                item(key = "qr_box") {
                    Box(
                        modifier = Modifier
                            .size(136.dp)
                            .background(Color.White, shape = RoundedCornerShape(12.dp))
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = cachedImageBmp,
                            contentDescription = "WhatsApp Pairing QR",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                item(key = "qr_hint") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "Pindai dengan WhatsApp iPhone:",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF25D366),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "Pengaturan > Perangkat Tertaut",
                            fontSize = 10.sp,
                            color = Color(0xFFCBD5E1),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            statusText,
                            fontSize = 9.sp,
                            color = Color(0xFF94A3B8),
                            textAlign = TextAlign.Center
                        )
                    }
                }

                item(key = "refresh_qr_btn") {
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            viewModel.reconnectWhatsApp()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Muat Ulang QR", fontSize = 11.sp)
                        }
                    }
                }
            } else {
                if (!isOnline) {
                    item(key = "wifi_warning") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .background(Color(0xFF332005), RoundedCornerShape(14.dp))
                                .padding(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.WifiOff,
                                contentDescription = null,
                                tint = Color(0xFFFBBF24),
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Wi-Fi Jam Belum Terhubung",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFBBF24)
                            )
                            Text(
                                "Aktifkan Wi-Fi di jam agar jam dapat terhubung ke WhatsApp dan Web Controller.",
                                fontSize = 9.sp,
                                color = Color(0xFFE2E8F0),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }

                    item(key = "wifi_settings_btn") {
                        Button(
                            onClick = {
                                HapticManager.playBezelTick(context)
                                runCatching {
                                    val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Wifi, contentDescription = null, tint = Color.Black, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Buka Pengaturan Wi-Fi", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                            }
                        }
                    }
                } else {
                    item(key = "standalone_connect_btn") {
                        Button(
                            onClick = {
                                HapticManager.playBezelTick(context)
                                viewModel.connectWhatsApp()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF14532D))
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Chat, contentDescription = null, tint = Color(0xFF25D366), modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Tampilkan QR di Jam (Opsi Standalone)", fontSize = 10.sp, color = Color(0xFF86EFAC))
                            }
                        }
                    }
                }
            }
        }

        item(key = "sp_back") { Spacer(modifier = Modifier.height(6.dp)) }

        item(key = "back_btn") {
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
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

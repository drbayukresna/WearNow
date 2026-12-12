package com.wearos.ancsbridge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import com.wearos.ancsbridge.BuildConfig
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.ota.OtaUpdateState
import com.wearos.ancsbridge.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun OtaUpdateScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val otaState by viewModel.otaState.collectAsState()
    var autoCheckEnabled by remember { mutableStateOf(viewModel.isAutoOtaEnabled()) }
    val repoDisplay = remember(otaState) { viewModel.getOtaRepoDisplay() }

    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }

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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Cloud OTA Update",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF60A5FA)
                    )
                }
            }
        }

        // Current version & GitHub Repo Info Card
        item(key = "info_card") {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .background(Color(0xFF1E293B), RoundedCornerShape(14.dp))
                    .padding(10.dp)
            ) {
                Text(
                    text = "Versi Terpasang: v${BuildConfig.VERSION_NAME}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Build #${BuildConfig.VERSION_CODE} • $repoDisplay",
                    fontSize = 9.5.sp,
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }

        item(key = "sp1") { Spacer(modifier = Modifier.height(4.dp)) }

        // Live OTA Status Card
        item(key = "state_card") {
            OtaStatusCard(otaState = otaState)
        }

        item(key = "sp2") { Spacer(modifier = Modifier.height(4.dp)) }

        // Primary Action Button based on State
        when (val s = otaState) {
            is OtaUpdateState.UpdateAvailable -> {
                item(key = "install_btn") {
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            viewModel.installAvailableOtaUpdate()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = Color.Black,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Unduh & Pasang v${s.release.versionName}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            is OtaUpdateState.PermissionRequired -> {
                item(key = "perm_btn") {
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            viewModel.openOtaPermissionSettings()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Security,
                                contentDescription = null,
                                tint = Color.Black,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Izinkan Install APK",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Black
                            )
                        }
                    }
                }
                if (s.release != null) {
                    item(key = "sp_retry_perm") { Spacer(modifier = Modifier.height(4.dp)) }
                    item(key = "retry_install_btn") {
                        Button(
                            onClick = {
                                HapticManager.playBezelTick(context)
                                viewModel.installAvailableOtaUpdate()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                        ) {
                            Text("Lanjutkan Pasang v${s.release.versionName}", fontSize = 10.5.sp)
                        }
                    }
                }
            }
            is OtaUpdateState.Checking,
            is OtaUpdateState.Downloading,
            is OtaUpdateState.Verifying,
            is OtaUpdateState.Installing -> {
                // Busy — action button suppressed while task runs
            }
            else -> {
                item(key = "check_btn") {
                    Button(
                        onClick = {
                            HapticManager.playBezelTick(context)
                            viewModel.checkForOtaUpdate()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Cek Update GitHub",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        item(key = "sp3") { Spacer(modifier = Modifier.height(4.dp)) }

        // Auto-Check Toggle
        item(key = "auto_toggle") {
            Button(
                onClick = {
                    HapticManager.playBezelTick(context)
                    val next = !autoCheckEnabled
                    viewModel.setAutoOtaEnabled(next)
                    autoCheckEnabled = next
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (autoCheckEnabled) Color(0xFF14532D) else Color(0xFF334155)
                )
            ) {
                Text(
                    if (autoCheckEnabled) "Auto-Cek OTA: AKTIF" else "Auto-Cek OTA: NONAKTIF",
                    fontSize = 10.5.sp,
                    color = if (autoCheckEnabled) Color(0xFF86EFAC) else Color(0xFFE2E8F0)
                )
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
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Kembali", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun OtaStatusCard(otaState: OtaUpdateState) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .background(Color(0xFF0F172A), RoundedCornerShape(14.dp))
            .padding(10.dp)
    ) {
        when (otaState) {
            is OtaUpdateState.Idle -> {
                Text(
                    text = "Siap memeriksa rilis terbaru dari GitHub Releases via Wi-Fi.",
                    fontSize = 10.5.sp,
                    color = Color(0xFFCBD5E1),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.Checking -> {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Memeriksa GitHub Releases...",
                    fontSize = 11.sp,
                    color = Color(0xFF93C5FD),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.UpToDate -> {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Sudah Versi Terbaru (v${otaState.currentVersionName})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF10B981),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.UpdateAvailable -> {
                Text(
                    text = "Versi Baru: v${otaState.release.versionName}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF4ADE80),
                    textAlign = TextAlign.Center
                )
                if (otaState.release.changelog.isNotBlank()) {
                    Text(
                        text = otaState.release.changelog,
                        fontSize = 10.sp,
                        color = Color(0xFFCBD5E1),
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            is OtaUpdateState.Downloading -> {
                Text(
                    text = "Mengunduh ${otaState.progress}%",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF60A5FA)
                )
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0xFF1E293B))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth((otaState.progress / 100f).coerceIn(0.02f, 1f))
                            .background(Color(0xFF3B82F6))
                    )
                }
                val sizeLabel = if (otaState.totalMb > 0f) {
                    String.format(Locale.US, "%.1f / %.1f MB", otaState.downloadedMb, otaState.totalMb)
                } else {
                    String.format(Locale.US, "%.1f MB", otaState.downloadedMb)
                }
                Text(
                    text = sizeLabel,
                    fontSize = 9.5.sp,
                    color = Color(0xFF94A3B8),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            is OtaUpdateState.Verifying -> {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Memverifikasi SHA-256 APK...",
                    fontSize = 11.sp,
                    color = Color(0xFF93C5FD),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.Installing -> {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Memasang update di jam...",
                    fontSize = 11.sp,
                    color = Color(0xFF4ADE80),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.PermissionRequired -> {
                Text(
                    text = "Izin 'Install Unknown Apps' diperlukan sekali untuk pemasangan otomatis.",
                    fontSize = 10.5.sp,
                    color = Color(0xFFFBBF24),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.Installed -> {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Update v${otaState.versionName} Berhasil!",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF10B981),
                    textAlign = TextAlign.Center
                )
            }
            is OtaUpdateState.Error -> {
                Icon(
                    Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = Color(0xFFF87171),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = otaState.message,
                    fontSize = 10.sp,
                    color = Color(0xFFFCA5A5),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

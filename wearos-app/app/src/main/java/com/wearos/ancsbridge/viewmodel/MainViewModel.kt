package com.wearos.ancsbridge.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ams.MediaState
import com.wearos.ancsbridge.ble.BleAdvertiserManager
import com.wearos.ancsbridge.ble.BleScanner
import com.wearos.ancsbridge.model.AppFilterManager
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.model.PairedDeviceStore
import com.wearos.ancsbridge.model.SavedDevice
import com.wearos.ancsbridge.ota.OtaUpdateManager
import com.wearos.ancsbridge.ota.OtaUpdateState
import com.wearos.ancsbridge.health.HealthRecord
import com.wearos.ancsbridge.web.WearWebServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@SuppressLint("MissingPermission")
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val scanner = BleScanner(application)
    val pairedDeviceStore = PairedDeviceStore(application)
    val appFilterManager = AppFilterManager(application)

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    // Observe the service's shared connection state directly
    val connectionState: StateFlow<ConnectionState> = AncsService.sharedConnectionState

    // Observe iPhone battery level from GATT Battery Service (Priority 3)
    val iphoneBatteryLevel: StateFlow<Int?> = AncsService.sharedBatteryLevel

    // Observe real-time BioActive Heart Rate & Rhythm data
    val healthRecord: StateFlow<HealthRecord> = AncsService.sharedHealthRecord
    val isMeasuringVitals: StateFlow<Boolean> = AncsService.isMeasuringVitals
    val vitalsCountdown: StateFlow<Int> = AncsService.vitalsCountdown
    val isWebServerRunning: StateFlow<Boolean> = AncsService.isWebServerRunning
    val webServerPin: StateFlow<String?> = AncsService.webServerPin
    val isWatchOnBody: StateFlow<Boolean> = AncsService.isWatchOnBody
    val mediaState: StateFlow<MediaState> = AncsService.sharedMediaState

    // Smartwatch BLE Advertiser & Peripheral Manager
    val advertiserManager = BleAdvertiserManager(application)
    val isAdvertising: StateFlow<Boolean> = advertiserManager.isAdvertising
    val advertiseStatus: StateFlow<String> = advertiserManager.statusText
    val advertisedName: StateFlow<String> = advertiserManager.deviceName

    // WhatsApp Multi-Device Companion (Option B)
    val waQrBitmap: StateFlow<android.graphics.Bitmap?> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.qrBitmap
    val waStatusText: StateFlow<String> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.statusText
    val isWaConnected: StateFlow<Boolean> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isConnected
    val isWaPaired: StateFlow<Boolean> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isPaired
    val isWaOnline: StateFlow<Boolean> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isOnline
    val waAccountJid: StateFlow<String?> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.accountJid
    val waRecentCount: StateFlow<Int> = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.recentCount

    fun ensureWhatsAppInitialized() = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.ensureInitialized(getApplication())
    fun connectWhatsApp() = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.connect(getApplication())
    fun reconnectWhatsApp() = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.reconnect(getApplication())
    fun logoutWhatsApp() = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.logout()

    enum class PairingQrMode(val title: String, val badge: String) {
        BLUETOOTH_DIRECT("Bluetooth iPhone", "Tanpa IP • Langsung ke Pengaturan"),
        BONJOUR_WEB("Bonjour Web", "wearnow.local:8080")
    }

    private val _pairingQrMode = MutableStateFlow(PairingQrMode.BLUETOOTH_DIRECT)
    val pairingQrMode: StateFlow<PairingQrMode> = _pairingQrMode.asStateFlow()

    fun togglePairingQrMode() {
        _pairingQrMode.value = if (_pairingQrMode.value == PairingQrMode.BLUETOOTH_DIRECT) {
            PairingQrMode.BONJOUR_WEB
        } else {
            PairingQrMode.BLUETOOTH_DIRECT
        }
        generatePairingQrCode()
    }

    private val _pairQrBitmap = MutableStateFlow<android.graphics.Bitmap?>(null)
    val pairQrBitmap: StateFlow<android.graphics.Bitmap?> = _pairQrBitmap.asStateFlow()

    fun startPairingMode() {
        advertiserManager.startAdvertising("Galaxy Watch 6 Classic")
        advertiserManager.onDeviceConnected = { device ->
            connectToDevice(device.address)
        }
        generatePairingQrCode()
    }

    fun stopPairingMode() {
        advertiserManager.stopAdvertising()
    }

    fun generatePairingQrCode() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val qrContent = when (_pairingQrMode.value) {
                PairingQrMode.BLUETOOTH_DIRECT -> "App-Prefs:root=Bluetooth"
                PairingQrMode.BONJOUR_WEB -> "http://wearnow.local:8080/pair"
            }
            val bmp = com.wearos.ancsbridge.web.QrCodeHelper.generateQrBitmap(qrContent, 260)
            _pairQrBitmap.value = bmp
        }
    }

    fun togglePlayPause() = AncsService.mediaTogglePlayPause()
    fun nextTrack() = AncsService.mediaNext()
    fun previousTrack() = AncsService.mediaPrev()
    fun volumeUp() = AncsService.mediaVolumeUp()
    fun volumeDown() = AncsService.mediaVolumeDown()

    private val _qrBitmap = MutableStateFlow<android.graphics.Bitmap?>(null)
    val qrBitmap: StateFlow<android.graphics.Bitmap?> = _qrBitmap.asStateFlow()

    fun measureVitals() {
        AncsService.measureVitals(15)
    }

    fun toggleWebServer(enable: Boolean? = null) {
        AncsService.toggleWebServer(enable)
    }

    fun prepareQrCode(url: String?) {
        if (url == null) {
            _qrBitmap.value = null
            return
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val bmp = com.wearos.ancsbridge.web.QrCodeHelper.generateQrBitmap(url, 240)
            _qrBitmap.value = bmp
        }
    }

    private val _scanStatus = MutableStateFlow("")
    val scanStatus: StateFlow<String> = _scanStatus.asStateFlow()

    private var scanJob: Job? = null

    val isBluetoothEnabled: Boolean get() = scanner.isBluetoothEnabled

    private val discoveredAppleDevices = mutableMapOf<String, ScanResult>()

    val savedDevices: List<SavedDevice>
        get() = pairedDeviceStore.getSavedDevices()

    fun getServerUrl(): String? = WearWebServer.getServerUrl()

    /**
     * Dual-Phase Scanner:
     * Phase 1 (5s): Scans for WearBridge Companion App.
     * Phase 2 (7s): Scans for native Apple devices directly (no companion app required!).
     */
    fun scanAndConnect() {
        if (_isScanning.value) return
        _isScanning.value = true
        _scanStatus.value = "Searching for iPhone..."
        discoveredAppleDevices.clear()

        scanJob = viewModelScope.launch {
            var found = false

            // Phase 1: Companion app scan (5 seconds)
            val companionJob = launch {
                try {
                    scanner.scanForCompanion().collect { result ->
                        found = true
                        val name = result.device.name ?: result.device.address
                        Log.i("MainViewModel", "Found companion app: $name rssi=${result.rssi}")
                        _scanStatus.value = "Found iPhone ($name)! Connecting..."
                        stopScan()
                        connectToDevice(result.device.address)
                    }
                } catch (e: Exception) {
                    Log.d("MainViewModel", "Companion scan info: ${e.message}")
                }
            }

            delay(5_000)

            if (!found && _isScanning.value) {
                companionJob.cancel()
                _scanStatus.value = "Looking for native iPhone BLE...\n(Open Settings > Bluetooth on iPhone)"

                // Phase 2: Native Apple device scan (7 seconds)
                try {
                    scanner.scan().collect { result ->
                        val name = result.device.name ?: ""
                        discoveredAppleDevices[result.device.address] = result
                        Log.d("MainViewModel", "Discovered Apple BLE: ${result.device.address} ($name, rssi=${result.rssi})")

                        if (name.contains("iPhone", ignoreCase = true) ||
                            name.contains("Ancs", ignoreCase = true) ||
                            result.rssi > -65
                        ) {
                            found = true
                            _scanStatus.value = "Found ${if (name.isNotBlank()) name else "Apple Device"}! Connecting..."
                            stopScan()
                            connectToDevice(result.device.address)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("MainViewModel", "Native scan warning: ${e.message}")
                }
            }

            delay(7_000)
            if (!found && _isScanning.value) {
                if (discoveredAppleDevices.isNotEmpty()) {
                    connectToBestDevice()
                } else {
                    _scanStatus.value = "No iPhone found.\nMake sure Bluetooth is ON in iPhone Settings."
                    stopScan()
                }
            }
        }
    }

    private fun connectToBestDevice() {
        if (discoveredAppleDevices.isEmpty()) {
            _scanStatus.value = "No Apple devices found"
            return
        }

        // Pick device with strongest signal
        val best = discoveredAppleDevices.values
            .sortedByDescending { it.rssi }
            .first()

        val name = best.device.name ?: best.device.address
        Log.i("MainViewModel", "Connecting to strongest Apple device: $name rssi=${best.rssi}")
        _scanStatus.value = "Connecting to $name..."
        connectToDevice(best.device.address)
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    fun connectToDevice(address: String) {
        pairedDeviceStore.setActiveDevice(address)
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_CONNECT
            putExtra(AncsService.EXTRA_DEVICE_ADDRESS, address)
        }
        context.startForegroundService(intent)
    }

    fun switchToDevice(address: String) {
        disconnect()
        viewModelScope.launch {
            delay(500)
            connectToDevice(address)
        }
    }

    fun startService() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_START
        }
        context.startForegroundService(intent)
    }

    fun stopService() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun disconnect() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_DISCONNECT
        }
        context.startService(intent)
    }

    fun hasBondedIPhone(): Boolean {
        val context = getApplication<Application>()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter ?: return false
        return adapter.bondedDevices.any { device ->
            val name = device.name ?: ""
            name.contains("iPhone", ignoreCase = true) ||
                name.contains("AncsBrid", ignoreCase = true) ||
                name.contains("AncsBridge", ignoreCase = true) ||
                name.contains("WearBridge", ignoreCase = true) ||
                name.contains("WearBrid", ignoreCase = true) ||
                name.contains("WearNow", ignoreCase = true)
        }
    }

    fun clearAllNotifications() {
        val context = getApplication<Application>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.activeNotifications.forEach { sbn ->
            if (sbn.id != 1) { // Skip foreground service notification
                nm.cancel(sbn.id)
            }
        }
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_CLEAR_ALL
        }
        context.startService(intent)
    }

    fun sendTestNotification() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_TEST_NOTIFICATION
        }
        context.startForegroundService(intent)
    }

    val otaState: StateFlow<OtaUpdateState> = OtaUpdateManager.state

    fun checkForOtaUpdate() {
        viewModelScope.launch {
            OtaUpdateManager.checkForUpdate(getApplication(), autoDownloadAndInstall = false)
        }
    }

    fun installAvailableOtaUpdate() {
        val release = (otaState.value as? OtaUpdateState.UpdateAvailable)?.release
            ?: (otaState.value as? OtaUpdateState.PermissionRequired)?.release
            ?: OtaUpdateManager.getLatestKnownRelease()
            ?: return
        viewModelScope.launch {
            OtaUpdateManager.downloadAndInstall(getApplication(), release)
        }
    }

    fun openOtaPermissionSettings() {
        OtaUpdateManager.openUnknownSourcesSettings(getApplication())
    }

    fun getOtaRepoDisplay(): String {
        val app = getApplication<Application>()
        return "${OtaUpdateManager.getGithubOwner(app)}/${OtaUpdateManager.getGithubRepo(app)}"
    }

    fun isAutoOtaEnabled(): Boolean = OtaUpdateManager.isAutoCheckEnabled(getApplication())

    fun setAutoOtaEnabled(enabled: Boolean) {
        OtaUpdateManager.setAutoCheckEnabled(getApplication(), enabled)
    }

    override fun onCleared() {
        super.onCleared()
        stopScan()
        stopPairingMode()
    }
}

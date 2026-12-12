package com.wearos.ancsbridge.whatsapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.wearos.ancsbridge.ancs.AvatarManager
import com.wearos.ancsbridge.web.QrCodeHelper
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.pitchstone.tether.net.SocketFactoryProvider
import space.pitchstone.tether.session.WhatsAppManager

/**
 * Manages the native standalone WhatsApp Web Multi-Device connection on Wear OS.
 * Operates purely headless without requiring WebView or a companion phone daemon.
 * Initialized lazily to maintain 60 FPS performance on Galaxy Watch 6.
 * Completely crash-isolated: CoroutineExceptionHandler prevents any child error from killing the app process.
 * Wi-Fi Socket Binding: Routes sockets directly via Wi-Fi to bypass the BLE black hole on iPhone.
 */
object WhatsAppCompanionManager {

    private const val TAG = "WhatsAppCompanion"

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught WhatsApp background error: ${throwable.message}", throwable)
        _statusText.value = "Gagal memuat: ${throwable.message?.take(30) ?: "Error"}"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private var manager: WhatsAppManager? = null
    private var appContext: Context? = null

    private val _qrBitmap = MutableStateFlow<Bitmap?>(null)
    val qrBitmap: StateFlow<Bitmap?> = _qrBitmap.asStateFlow()

    private val _qrString = MutableStateFlow<String?>(null)
    val qrString: StateFlow<String?> = _qrString.asStateFlow()

    private val _statusText = MutableStateFlow("Belum Ditautkan")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isPaired = MutableStateFlow(false)
    val isPaired: StateFlow<Boolean> = _isPaired.asStateFlow()

    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _accountJid = MutableStateFlow<String?>(null)
    val accountJid: StateFlow<String?> = _accountJid.asStateFlow()

    private val _recentCount = MutableStateFlow(0)
    val recentCount: StateFlow<Int> = _recentCount.asStateFlow()

    /**
     * Lazy On-Demand Initializer.
     * Only touched when user navigates to the WhatsApp screen or explicitly links account.
     */
    @Synchronized
    fun ensureInitialized(context: Context) {
        try {
            val app = context.applicationContext
            appContext = app
            requestWifiNetwork(app)
            checkConnectivity(app)

            if (manager != null) {
                return
            }

            val config = WhatsAppManager.Config(
                databaseName = "wearbridge_wa.db",
                logTag = "WearNowWA",
                notificationTitle = "WearNow WhatsApp Sync",
                deviceName = "Galaxy Watch (WearNow)"
            )

            val m = WhatsAppManager(
                context = app,
                config = config,
                onMessages = { messages ->
                    handleIncomingMessages(app, messages)
                }
            )
            manager = m

            // Observe tether manager state
            scope.launch {
                m.state.collect { st ->
                    _statusText.value = translateStatus(st.status)
                    _isConnected.value = st.connected
                    _isPaired.value = st.paired || st.alreadyLinked
                    _accountJid.value = st.deviceJid
                    _recentCount.value = st.recent.size

                    val latestQr = st.qrCodes.lastOrNull()
                    if (!st.connected && !latestQr.isNullOrBlank()) {
                        _qrString.value = latestQr
                        withContext(Dispatchers.Default) {
                            runCatching {
                                val bmp = QrCodeHelper.generateQrBitmap(latestQr, 240)
                                _qrBitmap.value = bmp
                            }.onFailure {
                                Log.w(TAG, "Failed to render QR bitmap: ${it.message}")
                            }
                        }
                    } else {
                        _qrBitmap.value = null
                        if (st.connected) {
                            _qrString.value = null
                        }
                    }
                }
            }

            // Start reading credentials / restore session in background
            scope.launch(Dispatchers.IO) {
                try {
                    m.start()
                } catch (t: Throwable) {
                    Log.w(TAG, "m.start error: ${t.message}")
                }
            }
            Log.i(TAG, "WhatsAppCompanionManager lazily initialized with Wi-Fi binding guard")
        } catch (t: Throwable) {
            Log.e(TAG, "Error initializing WhatsApp companion: ${t.message}", t)
            _statusText.value = "Init error: ${t.message?.take(25)}"
        }
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun requestWifiNetwork(context: Context) {
        try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            if (networkCallback == null) {
                val request = android.net.NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()

                networkCallback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        Log.i(TAG, "Wi-Fi network acquired and bound to process: $network")
                        try {
                            cm.bindProcessToNetwork(network)
                        } catch (e: Exception) {
                            Log.w(TAG, "bindProcessToNetwork error: $e")
                        }
                        SocketFactoryProvider.socketFactory = network.socketFactory
                        SocketFactoryProvider.dns = object : okhttp3.Dns {
                            override fun lookup(hostname: String): List<java.net.InetAddress> {
                                return runCatching { network.getAllByName(hostname).toList() }.getOrDefault(emptyList())
                            }
                        }
                        _isOnline.value = true
                    }

                    override fun onLost(network: android.net.Network) {
                        Log.w(TAG, "Wi-Fi network lost: $network")
                    }
                }
                cm.requestNetwork(request, networkCallback!!)
                Log.i(TAG, "Registered Wi-Fi NetworkRequest with ConnectivityManager")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request Wi-Fi network: ${e.message}")
        }
    }

    @Synchronized
    fun releaseWifiNetwork(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            networkCallback?.let { cb ->
                runCatching { cm?.unregisterNetworkCallback(cb) }
            }
            networkCallback = null
            runCatching { cm?.bindProcessToNetwork(null) }
            SocketFactoryProvider.socketFactory = null
            SocketFactoryProvider.dns = null
            Log.i(TAG, "Released Wi-Fi NetworkRequest and process binding (battery saver)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release Wi-Fi network: ${e.message}")
        }
    }

    fun checkConnectivity(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            var wifiNet: android.net.Network? = null

            cm?.allNetworks?.forEach { net ->
                val caps = cm.getNetworkCapabilities(net)
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    wifiNet = net
                }
            }

            if (wifiNet != null) {
                val targetNet = wifiNet!!
                try {
                    cm?.bindProcessToNetwork(targetNet)
                } catch (_: Exception) {}
                SocketFactoryProvider.socketFactory = targetNet.socketFactory
                SocketFactoryProvider.dns = object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> {
                        return runCatching { targetNet.getAllByName(hostname).toList() }.getOrDefault(emptyList())
                    }
                }
                _isOnline.value = true
                true
            } else {
                val active = cm?.activeNetwork
                val caps = cm?.getNetworkCapabilities(active)
                val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                _isOnline.value = online
                online
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun translateStatus(raw: String): String {
        return when {
            raw.contains("Scan the QR", ignoreCase = true) -> "Pindai QR di iPhone (Perangkat Tertaut)"
            raw.contains("Connected", ignoreCase = true) -> "Terhubung"
            raw.contains("Connecting", ignoreCase = true) -> "Menghubungkan..."
            raw.contains("Logging out", ignoreCase = true) -> "Memutuskan akun..."
            raw.contains("Not linked", ignoreCase = true) -> "Belum Ditautkan"
            raw.contains("Linked", ignoreCase = true) -> "Tertaut"
            raw.contains("Waiting for network", ignoreCase = true) -> "Menunggu Wi-Fi Jam..."
            raw.contains("Reconnecting", ignoreCase = true) -> "Menghubungkan Ulang..."
            raw.contains("Disconnected", ignoreCase = true) -> "Terputus"
            else -> raw
        }
    }

    private fun handleIncomingMessages(context: Context, messages: List<WhatsAppManager.Received>) {
        for (msg in messages) {
            val sender = msg.senderName ?: msg.phone ?: continue
            val cleanName = sender.trim()
            val thumb = msg.media?.thumbnail
            if (thumb != null && thumb.isNotEmpty()) {
                runCatching {
                    val bmp = BitmapFactory.decodeByteArray(thumb, 0, thumb.size)
                    if (bmp != null) {
                        AvatarManager.saveAvatarToDisk(context, cleanName.lowercase(), bmp)
                        msg.phone?.let { phone ->
                            val cleanPhone = phone.replace(Regex("[^0-9]"), "")
                            if (cleanPhone.isNotBlank()) {
                                AvatarManager.saveAvatarToDisk(context, cleanPhone, bmp)
                            }
                        }
                        Log.i(TAG, "Cached incoming media thumbnail for: $cleanName")
                    }
                }
            }
        }
    }

    fun connect(context: Context? = null) {
        try {
            val ctx = context ?: appContext
            if (ctx != null) {
                val online = checkConnectivity(ctx)
                if (!online) {
                    _statusText.value = "Wi-Fi Jam Belum Terhubung"
                    return
                }
            }
            _statusText.value = "Menghubungkan ke WhatsApp..."
            manager?.connect()
        } catch (t: Throwable) {
            Log.e(TAG, "Error connecting WhatsApp: ${t.message}", t)
            _statusText.value = "Gagal: ${t.message?.take(30)}"
        }
    }

    fun reconnect(context: Context? = null) {
        try {
            val ctx = context ?: appContext
            if (ctx != null) {
                val online = checkConnectivity(ctx)
                if (!online) {
                    _statusText.value = "Wi-Fi Jam Belum Terhubung"
                    return
                }
            }
            manager?.reconnect()
        } catch (t: Throwable) {
            Log.e(TAG, "Error reconnecting WhatsApp: ${t.message}", t)
            _statusText.value = "Gagal: ${t.message?.take(30)}"
        }
    }

    fun logout() {
        try {
            manager?.logout()
            releaseWifiNetwork()
            _qrBitmap.value = null
            _qrString.value = null
            _isConnected.value = false
            _isPaired.value = false
            _accountJid.value = null
            _statusText.value = "Belum Ditautkan"
        } catch (t: Throwable) {
            Log.e(TAG, "Error logging out WhatsApp: ${t.message}", t)
        }
    }

    fun getManager(): WhatsAppManager? = manager
}

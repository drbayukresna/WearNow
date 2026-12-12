package com.wearos.ancsbridge.ancs

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ams.MediaState
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.BleScanner
import com.wearos.ancsbridge.ble.BondStateReceiver
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.complication.IphoneBatteryComplicationService
import com.wearos.ancsbridge.data.AppDatabase
import com.wearos.ancsbridge.data.NotificationEntity
import com.wearos.ancsbridge.health.HealthDataManager
import com.wearos.ancsbridge.health.HealthRecord
import com.wearos.ancsbridge.health.OffBodyDetector
import com.wearos.ancsbridge.model.AncsEvent
import com.wearos.ancsbridge.model.AncsNotification
import com.wearos.ancsbridge.model.AppFilterManager
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.ota.OtaUpdateManager
import com.wearos.ancsbridge.ui.AppleWatchAlertPayload
import com.wearos.ancsbridge.ui.AppleWatchNotificationActivity
import com.wearos.ancsbridge.ui.IncomingCallActivity
import com.wearos.ancsbridge.ui.MainActivity
import com.wearos.ancsbridge.web.WearWebServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.math.abs

/**
 * Foreground service that manages the BLE connection to iPhone and ANCS notification pipeline.
 *
 * Pipeline: BLE scan → connect → bond → subscribe → receive NS events →
 *           fetch attributes via CP → parse DS response → present Apple Watch animated overlay
 *           + mirror standard MessagingStyle notification into Wear OS tray.
 */
@SuppressLint("MissingPermission")
class AncsService : Service() {

    companion object {
        private const val TAG = "AncsService"
        private const val SERVICE_NOTIFICATION_ID = 1
        private const val NOTIFICATION_ID_BASE = 1000

        const val ACTION_START = "com.wearos.ancsbridge.START"
        const val ACTION_STOP = "com.wearos.ancsbridge.STOP"
        const val ACTION_CONNECT = "com.wearos.ancsbridge.CONNECT"
        const val ACTION_DISCONNECT = "com.wearos.ancsbridge.DISCONNECT"
        const val ACTION_RECONNECT = "com.wearos.ancsbridge.RECONNECT"
        const val ACTION_PERFORM_NOTIFICATION_ACTION = "com.wearos.ancsbridge.PERFORM_ACTION"
        const val ACTION_SEND_QUICK_REPLY = "com.wearos.ancsbridge.QUICK_REPLY"
        const val ACTION_CLEAR_ALL = "com.wearos.ancsbridge.CLEAR_ALL"
        const val ACTION_NOTIFICATION_DISMISSED = "com.wearos.ancsbridge.NOTIFICATION_DISMISSED"
        const val ACTION_TEST_NOTIFICATION = "com.wearos.ancsbridge.TEST_NOTIFICATION"
        const val EXTRA_DEVICE_ADDRESS = "device_address"
        const val EXTRA_ACTION_ID = "action_id"
        const val EXTRA_QUICK_REPLY_TEXT = "quick_reply_text"
        const val EXTRA_DISMISSED_UID = "dismissed_uid"
        const val NOTIFICATION_ID_CALL = 999
        private const val MAX_ACTIVE_NOTIFICATIONS = 20 // Android limit is 25; keep headroom

        var instance: AncsService? = null
            private set

        private var testCounter = 0

        /** Shared connection state observable by the ViewModel */
        private val _sharedConnectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val sharedConnectionState: StateFlow<ConnectionState> = _sharedConnectionState.asStateFlow()

        private val _sharedBatteryLevel = MutableStateFlow<Int?>(null)
        val sharedBatteryLevel: StateFlow<Int?> = _sharedBatteryLevel.asStateFlow()

        private val _sharedHealthRecord = MutableStateFlow(HealthRecord())
        val sharedHealthRecord: StateFlow<HealthRecord> = _sharedHealthRecord.asStateFlow()

        private val _isMeasuringVitals = MutableStateFlow(false)
        val isMeasuringVitals: StateFlow<Boolean> = _isMeasuringVitals.asStateFlow()

        private val _vitalsCountdown = MutableStateFlow(0)
        val vitalsCountdown: StateFlow<Int> = _vitalsCountdown.asStateFlow()

        private val _isWebServerRunning = MutableStateFlow(false)
        val isWebServerRunning: StateFlow<Boolean> = _isWebServerRunning.asStateFlow()

        private val _sharedMediaState = MutableStateFlow(MediaState())
        val sharedMediaState: StateFlow<MediaState> = _sharedMediaState.asStateFlow()

        private val _webServerPin = MutableStateFlow<String?>(null)
        val webServerPin: StateFlow<String?> = _webServerPin.asStateFlow()

        private val _isWatchOnBody = MutableStateFlow(true)
        val isWatchOnBody: StateFlow<Boolean> = _isWatchOnBody.asStateFlow()

        fun measureVitals(durationSeconds: Int = 15) {
            instance?.healthDataManager?.measureVitalsOnDemand(durationSeconds)
        }

        fun mediaTogglePlayPause() = instance?.connectionManager?.amsManager?.togglePlayPause()
        fun mediaNext() = instance?.connectionManager?.amsManager?.nextTrack()
        fun mediaPrev() = instance?.connectionManager?.amsManager?.previousTrack()
        fun mediaVolumeUp() = instance?.connectionManager?.amsManager?.volumeUp()
        fun mediaVolumeDown() = instance?.connectionManager?.amsManager?.volumeDown()

        fun toggleWebServer(enable: Boolean? = null) {
            instance?.let { s ->
                val target = enable ?: !s.wearWebServer.isRunning
                if (target) s.wearWebServer.start() else s.wearWebServer.stop()
            }
        }

        fun setAmsEnabled(enabled: Boolean) {
            instance?.let { s ->
                s.connectionManager.setAmsEnabled(enabled)
                if (!enabled) {
                    _sharedMediaState.value = MediaState()
                }
            }
        }

        fun setOffBodyPauseEnabled(enabled: Boolean) {
            instance?.let { s ->
                s.appFilterManager.isOffBodyPauseEnabled = enabled
                if (s::offBodyDetector.isInitialized) {
                    if (enabled) s.offBodyDetector.start() else s.offBodyDetector.stop()
                }
            }
        }

        fun isEffectiveBatterySaverNow(): Boolean = instance?.isEffectiveBatterySaver() ?: false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var connectionManager: BleConnectionManager
    private lateinit var scanner: BleScanner
    private lateinit var notificationManager: NotificationManager
    private lateinit var vibrator: Vibrator
    private lateinit var appFilterManager: AppFilterManager
    private lateinit var healthDataManager: HealthDataManager
    private lateinit var offBodyDetector: OffBodyDetector
    private lateinit var database: AppDatabase
    private lateinit var wearWebServer: WearWebServer

    private val dataSourceAssembler = DataSourceAssembler()
    private val appNameCache = mutableMapOf<String, String>()

    // Track active notification IDs in posting order (oldest first) for auto-cleanup
    private val activeNotificationIds = ArrayDeque<Int>()

    // Track conversation membership in-memory ONLY (so we never use shared Android group keys
    // that trigger GROUP_ALERT_SUMMARY silencing on Wear OS, while still cleaning up conversations
    // cleanly when an ANCS REMOVED event arrives from iPhone).
    private val uidToGroupKey = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val groupKeyToUids = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Long>>()
    private val uidToConvMeta = java.util.concurrent.ConcurrentHashMap<Long, Pair<String, String>>() // uid -> (appId, senderTitle)
    private val postedUidContentMap = java.util.concurrent.ConcurrentHashMap<Long, String>() // uid -> contentHash
    private val removedUids = java.util.Collections.synchronizedSet(java.util.LinkedHashSet<Long>())

    // Content fingerprint deduplication to prevent notification floods when iPhone reboots
    private val seenFingerprints = java.util.Collections.synchronizedSet(java.util.LinkedHashSet<String>())
    private val recentExactPacketMap = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Anti-Spam / Rate Limiting per Conversation / Group for vibration
    private val lastGroupVibrationMap = mutableMapOf<String, Long>()
    private var lastScreenWakeMs = 0L
    private var lastComplicationBattery: Int? = null
    private var lastComplicationUpdateMs = 0L
    private var dbInsertCount = 0

    @SuppressLint("WakelockTimeout")
    private fun wakeScreenBriefly(durationMs: Long = 2500L) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val now = System.currentTimeMillis()
            if (pm.isInteractive || now - lastScreenWakeMs < 4_000L) return
            lastScreenWakeMs = now
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "wearnow:notif_wake"
            )
            wakeLock.acquire(durationMs.coerceAtMost(2_500L))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to wake screen: ${e.message}")
        }
    }

    @Volatile
    private var subscriptionTime = 0L
    private var activeCallUid: Long = -1
    private var pendingRequestDeferred: CompletableDeferred<AncsNotification?>? = null

    // Serial queue for Control Point requests
    private val attributeRequestQueue = Channel<AttributeRequest>(Channel.BUFFERED)
    private var requestProcessorJob: Job? = null

    private data class AttributeRequest(
        val event: AncsEvent,
        val requestedAttributes: List<Int>
    )

    override fun onCreate() {
        super.onCreate()
        instance = this
        connectionManager = BleConnectionManager(this)
        scanner = BleScanner(this)
        notificationManager = getSystemService(NotificationManager::class.java)
        vibrator = getSystemService(Vibrator::class.java)
        appFilterManager = AppFilterManager(this)
        database = AppDatabase.getInstance(this)

        try {
            wearWebServer = WearWebServer(this)
            scope.launch { wearWebServer.isRunningFlow.collect { _isWebServerRunning.value = it } }
            scope.launch { wearWebServer.sessionPinFlow.collect { _webServerPin.value = it } }
        } catch (e: Exception) {
            Log.w(TAG, "WearWebServer init error: $e")
        }
        try {
            offBodyDetector = OffBodyDetector(this)
            scope.launch { offBodyDetector.isOnBody.collect { _isWatchOnBody.value = it } }
            if (appFilterManager.isOffBodyPauseEnabled) {
                offBodyDetector.start()
            }
        } catch (e: Exception) {
            Log.w(TAG, "OffBodyDetector init error: $e")
        }
        scope.launch {
            connectionManager.iphoneBatteryLevel.collect { level ->
                _sharedBatteryLevel.value = level
                val now = System.currentTimeMillis()
                val nullChanged = (level == null) != (lastComplicationBattery == null)
                val levelChangedEnough = level != null && lastComplicationBattery != null &&
                    abs(level - lastComplicationBattery!!) >= 2 &&
                    (now - lastComplicationUpdateMs >= 300_000L)
                if (nullChanged || levelChangedEnough) {
                    lastComplicationBattery = level
                    lastComplicationUpdateMs = now
                    IphoneBatteryComplicationService.requestUpdate(this@AncsService)
                }
            }
        }
        scope.launch {
            connectionManager.amsManager.mediaState.collectLatest { media ->
                _sharedMediaState.value = media
            }
        }
        try {
            healthDataManager = HealthDataManager(this)
            scope.launch { healthDataManager.currentHealthRecord.collect { _sharedHealthRecord.value = it } }
            scope.launch { healthDataManager.isMeasuring.collect { _isMeasuringVitals.value = it } }
            scope.launch { healthDataManager.countdownSeconds.collect { _vitalsCountdown.value = it } }
        } catch (e: Exception) {
            Log.w(TAG, "Health init error: $e")
        }

        // Register bond state receiver
        registerReceiver(connectionManager.bondStateReceiver, BondStateReceiver.intentFilter)

        // Register PhoneAccount for Telecom framework integration
        AncsConnectionService.registerPhoneAccount(this)

        startForeground(SERVICE_NOTIFICATION_ID, buildServiceNotification("Starting..."))

        // Listen for Notification Source events
        scope.launch {
            connectionManager.notificationSourceEvents.collect { data ->
                handleNotificationSourceEvent(data)
            }
        }

        // Listen for Data Source events
        scope.launch {
            connectionManager.dataSourceEvents.collect { data ->
                handleDataSourceEvent(data)
            }
        }

        // Listen for companion app call state events (Live Call Status feature)
        scope.launch {
            connectionManager.callStateEvents.collect { data ->
                handleCompanionCallState(data)
            }
        }

        // Update service notification and shared state based on connection state
        scope.launch {
            connectionManager.connectionState.collectLatest { state ->
                _sharedConnectionState.value = state

                val text = when (state) {
                    is ConnectionState.Idle -> {
                        subscriptionTime = 0L
                        "Idle"
                    }
                    is ConnectionState.Scanning -> {
                        subscriptionTime = 0L
                        "Scanning..."
                    }
                    is ConnectionState.Connecting -> {
                        subscriptionTime = 0L
                        "Connecting to ${state.deviceName ?: "iPhone"}..."
                    }
                    is ConnectionState.Bonding -> {
                        subscriptionTime = 0L
                        "Pairing with ${state.deviceName ?: "iPhone"}..."
                    }
                    is ConnectionState.Connected -> {
                        if (subscriptionTime == 0L) {
                            subscriptionTime = System.currentTimeMillis()
                        }
                        removedUids.clear()
                        "Connected to ${state.deviceName ?: "iPhone"}"
                    }
                    is ConnectionState.Disconnected -> {
                        subscriptionTime = 0L
                        "Disconnected"
                    }
                    is ConnectionState.Error -> {
                        subscriptionTime = 0L
                        "Error: ${state.message}"
                    }
                }
                notificationManager.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(text))
            }
        }

        // Start the attribute request processor
        startRequestProcessor()

        // Start periodic GitHub Releases OTA update check over Wi-Fi
        OtaUpdateManager.startPeriodicAutoCheck(this, scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, null -> {
                tryReconnectBonded()
            }
            ACTION_CONNECT -> {
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (address != null) {
                    val manager = getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
                    val device = manager.adapter.getRemoteDevice(address)
                    connectionManager.connect(device)
                }
            }
            ACTION_DISCONNECT -> {
                connectionManager.disconnect()
            }
            ACTION_RECONNECT -> {
                tryReconnectBonded()
            }
            ACTION_PERFORM_NOTIFICATION_ACTION -> {
                val uid = intent.getLongExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, -1)
                val actionId = intent.getIntExtra(EXTRA_ACTION_ID, -1)
                if (uid != -1L && actionId != -1) {
                    performNotificationAction(uid, actionId)
                }
            }
            ACTION_NOTIFICATION_DISMISSED -> {
                val uid = intent.getLongExtra(EXTRA_DISMISSED_UID, -1L)
                if (uid != -1L) {
                    Log.d(TAG, "Notification dismissed on watch uid=$uid")
                    removeNotificationAndGroup(uid, tellIphone = true)
                }
            }
            ACTION_SEND_QUICK_REPLY -> {
                val replyText = intent.getStringExtra(EXTRA_QUICK_REPLY_TEXT) ?: return START_STICKY
                val callerName = intent.getStringExtra("caller_name") ?: "Unknown"
                val payload = "$callerName|$replyText"
                Log.i(TAG, "Sending quick reply via BLE: $payload")
                connectionManager.writeQuickReply(payload)
            }
            ACTION_TEST_NOTIFICATION -> {
                triggerSampleAppleWatchNotification()
            }
            ACTION_CLEAR_ALL -> {
                Log.i(TAG, "Clearing all notifications (${activeNotificationIds.size} tracked)")
                activeNotificationIds.forEach { id ->
                    notificationManager.cancel(id)
                }
                activeNotificationIds.clear()
                uidToGroupKey.clear()
                groupKeyToUids.clear()
                uidToConvMeta.clear()
                postedUidContentMap.clear()
                notificationManager.cancel(NOTIFICATION_ID_CALL)
                sendBroadcast(Intent(AppleWatchNotificationActivity.ACTION_DISMISS_UID).apply {
                    setPackage(packageName)
                    putExtra(AppleWatchNotificationActivity.EXTRA_UID, -1L)
                })
                scope.launch(Dispatchers.IO) {
                    try {
                        database.notificationDao().clearAll()
                    } catch (e: Exception) {
                        Log.w(TAG, "DB clear error: $e")
                    }
                }
            }
            ACTION_STOP -> {
                connectionManager.disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        try {
            unregisterReceiver(connectionManager.bondStateReceiver)
        } catch (_: IllegalArgumentException) { }
        try { if (::healthDataManager.isInitialized) { healthDataManager.destroy() } } catch (_: Exception) {}
        try { if (::offBodyDetector.isInitialized) { offBodyDetector.stop() } } catch (_: Exception) {}
        try { if (::wearWebServer.isInitialized) { wearWebServer.stop() } } catch (_: Exception) {}
        connectionManager.destroy()
        attributeRequestQueue.close()
        scope.cancel()
    }

    private fun tryReconnectBonded() {
        val device = connectionManager.getBondedIPhone()
        if (device != null) {
            Log.i(TAG, "Found bonded device: ${device.name ?: device.address}")
            connectionManager.reconnect(device)
        } else {
            Log.i(TAG, "No bonded iPhone found")
        }
    }

    private fun handleNotificationSourceEvent(data: ByteArray) {
        val event = NotificationSourceParser.parse(data) ?: run {
            Log.w(TAG, "Failed to parse NS event")
            return
        }

        val now = System.currentTimeMillis()
        if (subscriptionTime == 0L) {
            subscriptionTime = now
        }

        Log.d(TAG, "NS event: id=${event.eventId} cat=${event.categoryId} flags=0x${event.eventFlags.toString(16)} uid=${event.notificationUid}")

        when {
            event.isAdded || event.isModified -> {
                // Skip pre-existing notifications at the NS level — don't even
                // fetch attributes. This avoids GATT writes that trigger system haptics.
                if (event.isPreExisting) {
                    Log.d(TAG, "Skipping pre-existing NS event uid=${event.notificationUid}")
                    return
                }

                // MODIFIED on active call = call was answered on iPhone.
                // Transition the call overlay to "Active on iPhone" state.
                if (event.isModified && event.isIncomingCall && activeCallUid == event.notificationUid) {
                    Log.i(TAG, "Call MODIFIED (answered on iPhone) uid=${event.notificationUid}")
                    vibrator.cancel()
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ANSWERED).apply {
                        setPackage(packageName)
                    })
                    return
                }

                if (event.isIncomingCall) {
                    Log.i(TAG, "Incoming call NS event (cat=1) uid=${event.notificationUid} — showing call screen NOW")
                    showIncomingCall(AncsNotification(
                        uid = event.notificationUid,
                        categoryId = event.categoryId,
                        eventFlags = event.eventFlags,
                        appIdentifier = "com.apple.mobilephone",
                        title = "Incoming Call",
                        subtitle = null,
                        message = "",
                        date = null,
                        appDisplayName = "Phone",
                        positiveActionLabel = "Answer",
                        negativeActionLabel = "Decline"
                    ))
                }

                // Build list of attributes to request
                val attrs = mutableListOf(
                    AncsConstants.ATTR_APP_IDENTIFIER,
                    AncsConstants.ATTR_TITLE,
                    AncsConstants.ATTR_SUBTITLE,
                    AncsConstants.ATTR_MESSAGE,
                    AncsConstants.ATTR_DATE
                )
                if (event.hasPositiveAction) attrs.add(AncsConstants.ATTR_POSITIVE_ACTION_LABEL)
                if (event.hasNegativeAction) attrs.add(AncsConstants.ATTR_NEGATIVE_ACTION_LABEL)

                if (event.isAdded) {
                    removedUids.remove(event.notificationUid)
                }

                // Enqueue attribute fetch (for all notifications including calls)
                scope.launch {
                    attributeRequestQueue.send(AttributeRequest(event, attrs))
                }
            }
            event.isRemoved -> {
                rememberRemovedUid(event.notificationUid)
                removeNotificationAndGroup(event.notificationUid, tellIphone = false)

                if (event.isIncomingCall || activeCallUid == event.notificationUid) {
                    Log.i(TAG, "Call ended (REMOVE) uid=${event.notificationUid}")
                    activeCallUid = -1
                    vibrator.cancel()
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    AncsConnectionService.endActiveCall()
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ENDED).apply {
                        setPackage(packageName)
                    })
                }
            }
        }
    }

    /**
     * Handle call state pushed from the iOS companion app via BLE.
     */
    private fun handleCompanionCallState(data: ByteArray) {
        if (data.isEmpty()) return
        val state = data[0]
        Log.i(TAG, "Companion call state: ${when (state) {
            AncsConstants.CALL_STATE_RINGING -> "ringing"
            AncsConstants.CALL_STATE_ACTIVE -> "active"
            AncsConstants.CALL_STATE_ENDED -> "ended"
            else -> "idle"
        }}")

        when (state) {
            AncsConstants.CALL_STATE_ACTIVE -> {
                if (activeCallUid != -1L) {
                    Log.i(TAG, "Companion: call answered on iPhone, transitioning overlay")
                    vibrator.cancel()
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ANSWERED).apply {
                        setPackage(packageName)
                    })
                }
            }
            AncsConstants.CALL_STATE_ENDED -> {
                if (activeCallUid != -1L) {
                    Log.i(TAG, "Companion: call ended on iPhone, dismissing overlay")
                    activeCallUid = -1
                    vibrator.cancel()
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    AncsConnectionService.endActiveCall()
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ENDED).apply {
                        setPackage(packageName)
                    })
                }
            }
        }
    }

    private fun handleDataSourceEvent(data: ByteArray) {
        val notification = dataSourceAssembler.onDataReceived(data)
        if (notification != null) {
            Log.i(TAG, "Notification complete: ${notification.title} - ${notification.message}")
            pendingRequestDeferred?.complete(notification)
            scope.launch {
                postNotification(notification)
            }
        }
    }

    private fun startRequestProcessor() {
        requestProcessorJob = scope.launch {
            for (request in attributeRequestQueue) {
                processAttributeRequest(request)
            }
        }
    }

    private suspend fun processAttributeRequest(request: AttributeRequest) {
        val event = request.event
        if (event.notificationUid in removedUids) {
            Log.d(TAG, "Skipping queued attribute fetch for already-removed uid=${event.notificationUid}")
            return
        }

        val deferred = CompletableDeferred<AncsNotification?>()
        pendingRequestDeferred = deferred

        dataSourceAssembler.expectNotificationAttributes(
            uid = event.notificationUid,
            requestedAttributes = request.requestedAttributes,
            category = event.categoryId,
            flags = event.eventFlags
        )

        val cpData = ControlPointWriter.buildGetNotificationAttributes(
            uid = event.notificationUid,
            hasPositiveAction = event.hasPositiveAction,
            hasNegativeAction = event.hasNegativeAction
        )

        // Retry Control Point write up to 3 times in case GATT is momentarily busy
        var success = false
        for (attempt in 1..3) {
            success = connectionManager.writeControlPoint(cpData)
            if (success) break
            Log.w(TAG, "Control Point busy for uid=${event.notificationUid} (attempt $attempt/3), retrying...")
            delay(150)
        }

        if (!success) {
            Log.e(TAG, "Failed to write Control Point for uid=${event.notificationUid} after retries")
            dataSourceAssembler.reset()
            pendingRequestDeferred = null
            return
        }

        try {
            withTimeout(2800L) {
                deferred.await()
            }
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Timeout waiting for notification attributes uid=${event.notificationUid}")
            dataSourceAssembler.reset()
        } finally {
            pendingRequestDeferred = null
        }

        delay(80)
    }

    private suspend fun postNotification(notification: AncsNotification) {
        if (notification.uid in removedUids) {
            Log.d(TAG, "Dropping notification uid=${notification.uid} because it was already removed on iPhone")
            return
        }

        val isPreExisting = notification.eventFlags and AncsConstants.EVENT_FLAG_PRE_EXISTING != 0

        Log.d(TAG, "postNotification: uid=${notification.uid} cat=${notification.categoryId} " +
            "flags=0x${notification.eventFlags.toString(16)} app=${notification.appIdentifier} " +
            "title='${notification.title}' sub='${notification.subtitle}' msg='${notification.message}' " +
            "date=${notification.date} preExisting=$isPreExisting")

        val appName = resolveAppName(notification.appIdentifier)
        val updatedNotification = notification.copy(appDisplayName = appName)

        // 1. Always register app into known apps registry so it appears in the Web Controller
        appFilterManager.registerKnownApp(notification.appIdentifier, appName ?: notification.appIdentifier)

        // Detect incoming calls by category OR by message content
        val callApps = setOf(
            "net.whatsapp.WhatsApp", "net.whatsapp.WhatsAppSMB",
            "com.apple.mobilephone", "com.apple.facetime"
        )
        val messageAndTitle = "${notification.message} ${notification.title}"
        val hasCallIndicator = messageAndTitle.contains("Incoming Call", ignoreCase = true) ||
            messageAndTitle.contains("Incoming Voice", ignoreCase = true) ||
            messageAndTitle.contains("Incoming Video", ignoreCase = true) ||
            messageAndTitle.contains("Incoming Audio", ignoreCase = true) ||
            messageAndTitle.contains("☎") ||
            messageAndTitle.contains("Audio Call", ignoreCase = true) ||
            messageAndTitle.contains("Video Call", ignoreCase = true) ||
            messageAndTitle.contains("Voice Call", ignoreCase = true) ||
            messageAndTitle.contains("is calling", ignoreCase = true) ||
            messageAndTitle.contains("Ringing", ignoreCase = true)
        val isIncomingCall = notification.categoryId == AncsConstants.CATEGORY_INCOMING_CALL ||
            (notification.positiveActionLabel != null && hasCallIndicator) ||
            (notification.appIdentifier in callApps && hasCallIndicator)

        if (isIncomingCall) {
            Log.i(TAG, "Showing incoming call screen for ${notification.title}")
            showIncomingCall(updatedNotification)
            return
        }

        // 2. Skip pre-existing notifications
        if (isPreExisting) {
            Log.d(TAG, "Skipping pre-existing notification uid=${notification.uid}")
            return
        }

        // 3. Filter ONLY genuine background sync noise (e.g. "Checking for new messages..."),
        // NEVER drop hidden lock-screen previews ("Notification", "Message", "Pesan") or title-only alerts!
        if (shouldIgnoreSystemNoise(notification.title, notification.subtitle, notification.message)) {
            Log.i(TAG, "Skipping background sync noise uid=${notification.uid} " +
                "title='${notification.title}' msg='${notification.message}'")
            return
        }

        val senderName = notification.title.ifEmpty { appName ?: notification.appIdentifier }
        val rawBody = when {
            notification.message.isNotBlank() -> notification.message
            !notification.subtitle.isNullOrBlank() -> notification.subtitle
            else -> ""
        }

        val now = System.currentTimeMillis()
        val parsedDate = parseAncsDateStrict(notification.date)
        // Use ANCS date only if it is within 10 minutes of watch clock (protects against watch/iPhone clock skew)
        val notifTime = if (parsedDate != null && abs(now - parsedDate) <= 600_000L) parsedDate else now

        // 4. Deduplicate unchanged MODIFIED events on the same UID and sub-2s duplicate BLE packets
        val contentKey = "${notification.appIdentifier}|${senderName.trim()}|${rawBody.trim()}"
        if (postedUidContentMap[notification.uid] == contentKey) {
            Log.d(TAG, "Skipping unchanged MODIFIED notification uid=${notification.uid}")
            return
        }
        val exactPacketKey = "$contentKey|${notification.date ?: ""}"
        val lastPacketTime = recentExactPacketMap[exactPacketKey] ?: 0L
        if (now - lastPacketTime < 1_800L) {
            Log.d(TAG, "Skipping duplicate BLE packet: $exactPacketKey")
            return
        }
        recentExactPacketMap[exactPacketKey] = now
        rememberFingerprint(exactPacketKey)
        postedUidContentMap[notification.uid] = contentKey

        // 5. Persist valid notification to Room Database so it appears in Notification Shades & Web Controller
        scope.launch(Dispatchers.IO) {
            try {
                database.notificationDao().insert(
                    NotificationEntity(
                        uid = notification.uid,
                        appIdentifier = notification.appIdentifier,
                        appDisplayName = appName ?: notification.appIdentifier,
                        title = senderName,
                        message = rawBody.ifBlank { appName ?: "Notifikasi" },
                        categoryId = notification.categoryId,
                        timestamp = notifTime
                    )
                )
                dbInsertCount++
                if (dbInsertCount % 20 == 0) {
                    database.notificationDao().trimOldNotifications(100)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error saving notification to DB: $e")
            }
        }

        // 6. Filter check for watch display: only display on watch if app is allowed
        if (!appFilterManager.isAppAllowed(notification.appIdentifier)) {
            Log.d(TAG, "Watch display skipped by app filter: ${notification.appIdentifier}")
            return
        }

        val isGroupChat = !notification.subtitle.isNullOrBlank() && notification.message.isNotBlank()
        val displayTitle = if (isGroupChat) notification.title.ifEmpty { senderName } else senderName
        val senderInGroup = if (isGroupChat) notification.subtitle else null

        // Smart Media Tag Detection
        var formattedMessage = rawBody
        val isMedia = rawBody.contains("📷") ||
            rawBody.contains("Photo", ignoreCase = true) ||
            rawBody.contains("Foto", ignoreCase = true) ||
            rawBody.contains("Video", ignoreCase = true) ||
            rawBody.contains("Voice message", ignoreCase = true) ||
            rawBody.contains("Audio", ignoreCase = true) ||
            rawBody.contains("Sticker", ignoreCase = true) ||
            rawBody.contains("Stiker", ignoreCase = true)

        if (isMedia && !formattedMessage.startsWith("[") && !formattedMessage.startsWith("📷") &&
            !formattedMessage.startsWith("🎥") && !formattedMessage.startsWith("🎙") && !formattedMessage.startsWith("🎭")
        ) {
            val badge = when {
                rawBody.contains("Video", ignoreCase = true) -> "🎥 "
                rawBody.contains("Voice", ignoreCase = true) || rawBody.contains("Audio", ignoreCase = true) -> "🎙️ "
                rawBody.contains("Sticker", ignoreCase = true) || rawBody.contains("Stiker", ignoreCase = true) -> "🎭 "
                else -> "📷 "
            }
            formattedMessage = "$badge$formattedMessage"
        }

        val isImportant = (notification.eventFlags and AncsConstants.EVENT_FLAG_IMPORTANT) != 0

        deliverAppleWatchNotification(
            uid = notification.uid,
            appIdentifier = notification.appIdentifier,
            appName = appName ?: notification.appIdentifier,
            displayTitle = displayTitle,
            senderInGroup = senderInGroup,
            messageBody = formattedMessage,
            notifTime = notifTime,
            categoryId = notification.categoryId,
            isImportant = isImportant,
            positiveActionLabel = notification.positiveActionLabel,
            negativeActionLabel = notification.negativeActionLabel,
            mediaBitmap = null
        )
    }

    /**
     * Delivers both:
     * 1. The Apple Watch animated overlay (Short-Look -> Long-Look fluid morph), AND
     * 2. A native Wear OS MessagingStyle notification (unique group key, no RemoteViews)
     *    so notifications always appear reliably in the Wear OS tray & heads-up fallback.
     */
    fun deliverAppleWatchNotification(
        uid: Long,
        appIdentifier: String,
        appName: String,
        displayTitle: String,
        senderInGroup: String?,
        messageBody: String,
        notifTime: Long,
        categoryId: Int,
        isImportant: Boolean = false,
        positiveActionLabel: String? = null,
        negativeActionLabel: String? = null,
        mediaBitmap: Bitmap? = null
    ) {
        val alarmApps = setOf("com.apple.mobiletimer", "com.apple.reminders", "com.apple.mobilecal")
        val alertChannelId = if (appIdentifier in alarmApps) {
            AncsApplication.CHANNEL_SCHEDULE
        } else {
            AncsApplication.channelForCategory(categoryId)
        }
        val iconResId = AppIconMapper.getIconResId(appIdentifier, categoryId)
        val brandColorInt = AppIconMapper.getBrandColor(appIdentifier, categoryId)
        val isComm = AvatarManager.isCommunicationApp(appIdentifier, categoryId)
        val actualSender = senderInGroup ?: displayTitle
        val notifId = notificationIdForUid(abs(uid))

        val avatarBitmap = if (isComm) {
            AvatarManager.getAvatar(this, appIdentifier, actualSender, senderInGroup, categoryId)
        } else {
            AppIconManager.getAppIcon(this, appIdentifier, categoryId)
        }

        val overlayPayload = AppleWatchAlertPayload(
            uid = uid,
            appIdentifier = appIdentifier,
            appName = appName,
            title = displayTitle,
            subtitle = senderInGroup,
            message = messageBody,
            timestamp = notifTime,
            categoryId = categoryId,
            brandColorInt = brandColorInt,
            isCommunicationApp = isComm,
            positiveActionLabel = positiveActionLabel,
            negativeActionLabel = negativeActionLabel,
            avatarBitmap = avatarBitmap,
            mediaBitmap = mediaBitmap,
            animationNonce = System.nanoTime()
        )
        AppleWatchNotificationActivity.publishPayload(overlayPayload)

        val appleWatchIntent = AppleWatchNotificationActivity.createIntent(this, overlayPayload)
        val appleWatchPendingIntent = PendingIntent.getActivity(
            this,
            notifId + 100_000,
            appleWatchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val deleteIntent = PendingIntent.getService(
            this,
            notifId + 250_000,
            Intent(this, AncsService::class.java).apply {
                action = ACTION_NOTIFICATION_DISMISSED
                putExtra(EXTRA_DISMISSED_UID, uid)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isTestNotification = uid >= 900_000L
        val effectiveBatterySaver = if (isTestNotification) false else isEffectiveBatterySaver()
        val offBodyPaused = !isTestNotification &&
            appFilterManager.isOffBodyPauseEnabled &&
            ::offBodyDetector.isInitialized &&
            !offBodyDetector.isOnBody.value
        val quietHoursPaused = !isTestNotification && appFilterManager.isQuietHoursActiveNow()
        val suppressInterruptions = offBodyPaused || quietHoursPaused

        val canDrawOverlays = Settings.canDrawOverlays(this)
        val isAppVisible = MainActivity.isInForeground || AppleWatchNotificationActivity.isShowing
        val canDirectLaunchOverlay = !effectiveBatterySaver && !suppressInterruptions && (canDrawOverlays || isAppVisible)

        var overlayLaunchedDirectly = false
        if (canDirectLaunchOverlay) {
            try {
                if (isImportant || appFilterManager.isWakeScreenEnabled) {
                    wakeScreenBriefly(2_500L)
                }
                startActivity(appleWatchIntent)
                overlayLaunchedDirectly = true
                Log.i(TAG, "Launched AppleWatchNotificationActivity directly for '$displayTitle'")
            } catch (e: Exception) {
                Log.w(TAG, "Direct launch of AppleWatchNotificationActivity failed: ${e.message}")
            }
        }

        // If the animated Apple Watch overlay is already showing on screen (or suppressed by
        // off-body / quiet hours), mirror silently into CHANNEL_TRAY_MIRROR so SystemUI
        // stores the notification without buzzing or popping over the active overlay.
        val targetChannel = if (overlayLaunchedDirectly || suppressInterruptions) {
            AncsApplication.CHANNEL_TRAY_MIRROR
        } else {
            alertChannelId
        }

        val effectiveBody = messageBody.ifBlank { appName }
        val personIcon = IconCompat.createWithBitmap(avatarBitmap)
        val senderPerson = Person.Builder()
            .setName(actualSender)
            .setIcon(personIcon)
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(senderPerson)
            .setConversationTitle(if (!senderInGroup.isNullOrBlank()) displayTitle else null)
            .setGroupConversation(!senderInGroup.isNullOrBlank())
            .addMessage(effectiveBody, notifTime, senderPerson)

        val builder = NotificationCompat.Builder(this, targetChannel)
            .setSmallIcon(iconResId)
            .setLargeIcon(avatarBitmap)
            .setContentTitle(displayTitle)
            .setContentText(effectiveBody)
            .setSubText(appName)
            .setTicker("$displayTitle: $effectiveBody")
            .setWhen(notifTime)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(appleWatchPendingIntent)
            .setDeleteIntent(deleteIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(androidCategory(categoryId))
            // Unique group key per notification prevents Android auto-grouping from adding SILENT flag!
            .setGroup("ancs_$uid")
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)

        if (mediaBitmap != null) {
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(mediaBitmap)
                    .bigLargeIcon(avatarBitmap)
                    .setBigContentTitle(displayTitle)
                    .setSummaryText(effectiveBody)
            )
        } else {
            builder.setStyle(messagingStyle)
        }

        if (!overlayLaunchedDirectly && !suppressInterruptions) {
            builder
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setSound(Settings.System.DEFAULT_NOTIFICATION_URI)
                .setFullScreenIntent(appleWatchPendingIntent, true)
        } else {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
        }

        if (positiveActionLabel != null && uid >= 0L) {
            val positiveIntent = PendingIntent.getBroadcast(
                this,
                notifId,
                Intent(NotificationActionReceiver.ACTION_POSITIVE).apply {
                    setPackage(packageName)
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, uid)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_check, positiveActionLabel, positiveIntent)
        }

        if (negativeActionLabel != null && uid >= 0L) {
            val negativeIntent = PendingIntent.getBroadcast(
                this,
                notifId + 500_000,
                Intent(NotificationActionReceiver.ACTION_NEGATIVE).apply {
                    setPackage(packageName)
                    putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, uid)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_close, negativeActionLabel, negativeIntent)
        }

        evictOldestIfNeeded()

        // Track conversation membership in-memory for clean removal on iPhone dismissal
        val convKey = "conv_${appIdentifier}_${displayTitle.hashCode()}"
        uidToGroupKey[uid] = convKey
        uidToConvMeta[uid] = appIdentifier to displayTitle
        val groupUids = groupKeyToUids.getOrPut(convKey) {
            java.util.Collections.synchronizedSet(mutableSetOf())
        }
        groupUids.add(uid)

        // IMPORTANT: Post notification BEFORE wakeScreenBriefly when relying on fullScreenIntent
        // so NotificationManagerService sees !isInteractive (AOD/screen-off) and auto-launches the overlay!
        notificationManager.notify(notifId, builder.build())
        if (!activeNotificationIds.contains(notifId)) {
            activeNotificationIds.addLast(notifId)
        }

        if (!overlayLaunchedDirectly && !effectiveBatterySaver && !suppressInterruptions) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val wasNonInteractive = (pm?.isInteractive == false) || (km?.isKeyguardLocked == true)
            val canUseFsi = notificationManager.canUseFullScreenIntent()

            // Best-effort direct start as backup
            try {
                startActivity(appleWatchIntent)
            } catch (_: Exception) {}

            // Wake screen after posting so either fullScreenIntent or heads-up banner lights up
            if ((isImportant || appFilterManager.isWakeScreenEnabled) && (!wasNonInteractive || !canUseFsi)) {
                scope.launch {
                    delay(120)
                    wakeScreenBriefly(2_500L)
                }
            }
        }

        // Apple Watch Taptic double-tap with per-conversation rate limit
        if (!suppressInterruptions) {
            val now = System.currentTimeMillis()
            val lastVibe = lastGroupVibrationMap[convKey] ?: 0L
            if (now - lastVibe >= 2_500L) {
                lastGroupVibrationMap[convKey] = now
                HapticManager.playMessageHaptic(this)
            }
        } else {
            Log.d(
                TAG,
                "Notification mirrored silently (offBodyPaused=$offBodyPaused, quietHours=$quietHoursPaused)"
            )
        }
    }

    private fun isEffectiveBatterySaver(): Boolean {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawCapacity = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batteryPercent = if (rawCapacity != null && rawCapacity in 1..100) rawCapacity else null
        val isCharging = bm?.isCharging == true
        return AppFilterManager.isEffectiveBatterySaverActive(
            manualEnabled = appFilterManager.isBatterySaverEnabled,
            autoEnabled = appFilterManager.isAutoBatterySaverEnabled,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            threshold = appFilterManager.autoBatterySaverThreshold
        )
    }

    private fun triggerSampleAppleWatchNotification() {
        val samples = listOf(
            Triple("net.whatsapp.WhatsApp", "Budi Santoso", "Halo! Notifikasi Apple Watch beserta animasi Short-Look & Long-Look sudah aktif di jam kamu 🚀"),
            Triple("com.apple.MobileSMS", "iMessage", "Pesan dari iPhone kini tampil dengan platter kaca watchOS yang halus."),
            Triple("com.burbn.instagram", "Instagram", "sari.wijaya menyukai cerita Anda dan mengirim pesan baru ✨")
        )
        val (appId, sender, body) = samples[testCounter % samples.size]
        testCounter++
        val appName = resolveAppName(appId) ?: "WhatsApp"
        val fakeUid = 900_000L + testCounter

        deliverAppleWatchNotification(
            uid = fakeUid,
            appIdentifier = appId,
            appName = appName,
            displayTitle = sender,
            senderInGroup = null,
            messageBody = body,
            notifTime = System.currentTimeMillis(),
            categoryId = AncsConstants.CATEGORY_SOCIAL,
            isImportant = true
        )
    }

    /**
     * Evict the oldest notifications to stay under the system limit.
     */
    private fun evictOldestIfNeeded() {
        while (activeNotificationIds.size >= MAX_ACTIVE_NOTIFICATIONS) {
            val oldId = activeNotificationIds.removeFirst()
            notificationManager.cancel(oldId)
            Log.d(TAG, "Auto-evicted oldest notification id=$oldId (${activeNotificationIds.size} active)")
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun showIncomingCall(notification: AncsNotification) {
        val callerName = notification.title.ifEmpty { "Incoming Call" }
        val appName = notification.appDisplayName ?: "Phone"

        if (activeCallUid == notification.uid) {
            if (callerName != "Incoming Call") {
                AncsConnectionService.activeConnection?.updateCallerName(callerName)
                sendBroadcast(Intent(IncomingCallActivity.ACTION_CALLER_NAME_UPDATED).apply {
                    setPackage(packageName)
                    putExtra(IncomingCallActivity.EXTRA_CALLER_NAME, callerName)
                })
                Log.i(TAG, "Updated caller name to '$callerName' for uid=${notification.uid}")
            }
            return
        }
        activeCallUid = notification.uid

        HapticManager.playCallPulse(this)

        AncsConnectionService.reportIncomingCall(
            this, notification.uid, callerName, appName
        )

        val callIntent = Intent(this, IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra(IncomingCallActivity.EXTRA_CALLER_NAME, callerName)
            putExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, notification.uid)
            putExtra(IncomingCallActivity.EXTRA_APP_NAME, appName)
        }
        try {
            startActivity(callIntent)
            Log.i(TAG, "Started IncomingCallActivity directly for '$callerName'")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start IncomingCallActivity: ${e.message}")
        }

        val fullScreenPendingIntent = PendingIntent.getActivity(
            this, 0, callIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val answerPendingIntent = PendingIntent.getActivity(
            this, 1, callIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePendingIntent = PendingIntent.getBroadcast(
            this, 2,
            Intent(NotificationActionReceiver.ACTION_NEGATIVE).apply {
                setPackage(packageName)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, notification.uid)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val caller = Person.Builder()
            .setName(callerName)
            .setImportant(true)
            .build()
        val callNotification = NotificationCompat.Builder(this, AncsApplication.CHANNEL_INCOMING_CALL)
            .setSmallIcon(R.drawable.ic_phone)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    caller, declinePendingIntent, answerPendingIntent
                )
            )
            .build()
        notificationManager.notify(NOTIFICATION_ID_CALL, callNotification)
        Log.i(TAG, "Posted CallStyle notification for '$callerName'")
    }

    private fun performNotificationAction(uid: Long, actionId: Int) {
        val data = ControlPointWriter.buildPerformNotificationAction(uid, actionId)
        connectionManager.writeControlPoint(data)
        vibrator.cancel()
        removeNotificationAndGroup(uid, tellIphone = false)
    }

    /**
     * Removes a notification by its ANCS UID, cancels any coalesced conversation siblings,
     * dismisses the Apple Watch overlay if active for this UID, and deletes from Room DB.
     */
    private fun removeNotificationAndGroup(uid: Long, tellIphone: Boolean) {
        if (tellIphone && uid >= 0L && uid < 900_000L) {
            val data = ControlPointWriter.buildPerformNotificationAction(uid, AncsConstants.ACTION_NEGATIVE)
            connectionManager.writeControlPoint(data)
        }

        val removedId = notificationIdForUid(abs(uid))
        notificationManager.cancel(removedId)
        activeNotificationIds.remove(removedId)
        postedUidContentMap.remove(uid)

        sendBroadcast(Intent(AppleWatchNotificationActivity.ACTION_DISMISS_UID).apply {
            setPackage(packageName)
            putExtra(AppleWatchNotificationActivity.EXTRA_UID, uid)
        })

        val convKey = uidToGroupKey.remove(uid)
        if (convKey != null) {
            val siblings = groupKeyToUids.remove(convKey)
            siblings?.forEach { siblingUid ->
                val sibId = notificationIdForUid(abs(siblingUid))
                notificationManager.cancel(sibId)
                activeNotificationIds.remove(sibId)
                uidToGroupKey.remove(siblingUid)
                postedUidContentMap.remove(siblingUid)
            }
        }

        val meta = uidToConvMeta.remove(uid)
        scope.launch(Dispatchers.IO) {
            try {
                database.notificationDao().deleteByUid(uid)
                if (meta != null) {
                    database.notificationDao().deleteByConversation(meta.first, meta.second)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to delete removed notification from DB: $e")
            }
        }
    }

    private fun rememberRemovedUid(uid: Long) {
        synchronized(removedUids) {
            if (removedUids.size >= 250) {
                val it = removedUids.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            removedUids.add(uid)
        }
    }

    private fun rememberFingerprint(fp: String) {
        synchronized(seenFingerprints) {
            if (seenFingerprints.size >= 300) {
                val it = seenFingerprints.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            seenFingerprints.add(fp)
        }
    }

    /**
     * Filters ONLY genuine background sync status noise (e.g. WhatsApp "Checking for new messages...").
     * Preserves hidden lock-screen previews ("Notification", "Message", "Pesan") and title-only reminders!
     */
    private fun shouldIgnoreSystemNoise(
        title: String,
        subtitle: String?,
        message: String
    ): Boolean {
        val cleanTitle = title.trim()
        val cleanSub = subtitle?.trim() ?: ""
        val cleanMsg = message.trim()

        if (cleanTitle.isEmpty() && cleanSub.isEmpty() && cleanMsg.isEmpty()) {
            return true
        }

        val syncNoise = setOf(
            "checking for new messages",
            "checking for new messages...",
            "memeriksa pesan baru",
            "memeriksa pesan baru...",
            "updating messages",
            "updating messages..."
        )
        return cleanMsg.lowercase() in syncNoise
    }

    private fun resolveAppName(appIdentifier: String): String? {
        if (appIdentifier.isEmpty()) return null
        appNameCache[appIdentifier]?.let { return it }

        val name = knownAppNames[appIdentifier] ?: run {
            appIdentifier.substringAfterLast(".")
        }
        appNameCache[appIdentifier] = name
        return name
    }

    private fun parseAncsDateStrict(date: String?): Long? {
        if (date.isNullOrBlank()) return null
        return try {
            val sdf = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.US)
            sdf.parse(date)?.time
        } catch (_: Exception) {
            null
        }
    }

    private fun androidCategory(categoryId: Int): String = when (categoryId) {
        AncsConstants.CATEGORY_INCOMING_CALL -> Notification.CATEGORY_CALL
        AncsConstants.CATEGORY_MISSED_CALL -> Notification.CATEGORY_MISSED_CALL
        AncsConstants.CATEGORY_VOICEMAIL -> Notification.CATEGORY_VOICEMAIL
        AncsConstants.CATEGORY_SOCIAL -> Notification.CATEGORY_SOCIAL
        AncsConstants.CATEGORY_SCHEDULE -> Notification.CATEGORY_EVENT
        AncsConstants.CATEGORY_EMAIL -> Notification.CATEGORY_EMAIL
        else -> Notification.CATEGORY_MESSAGE
    }

    private fun notificationIdForUid(uid: Long): Int =
        (NOTIFICATION_ID_BASE + (uid % 500_000)).toInt()

    private fun buildServiceNotification(text: String): Notification {
        val intent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, AncsApplication.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification_default)
            .setContentTitle("WearNow")
            .setContentText(text)
            .setContentIntent(intent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private val knownAppNames = mapOf(
        // Apple Apps
        "com.apple.MobileSMS" to "Messages",
        "com.apple.mobilephone" to "Phone",
        "com.apple.mobilemail" to "Mail",
        "com.apple.mobilecal" to "Calendar",
        "com.apple.facetime" to "FaceTime",
        "com.apple.reminders" to "Reminders",
        "com.apple.news" to "News",
        "com.apple.mobilenotes" to "Notes",
        "com.apple.Health" to "Health",
        "com.apple.Fitness" to "Fitness",
        "com.apple.weather" to "Weather",
        "com.apple.Maps" to "Maps",
        "com.apple.Music" to "Music",
        "com.apple.stocks" to "Stocks",
        "com.apple.camera" to "Camera",
        "com.apple.Passbook" to "Wallet",
        "com.apple.Preferences" to "Settings",
        "com.apple.mobiletimer" to "Clock",
        "com.apple.podcasts" to "Podcasts",
        "com.apple.findmy" to "Find My",
        "com.apple.Photos" to "Photos",
        "com.apple.TestFlight" to "TestFlight",
        "com.apple.AppStore" to "App Store",
        "com.apple.Passwords" to "Passwords",
        "com.apple.tips" to "Tips",
        "com.apple.shortcuts" to "Shortcuts",
        "com.apple.Home" to "Home",
        "com.apple.iBooks" to "Books",
        "com.apple.tv" to "TV",
        "com.apple.ScreenTimeNotifications" to "Screen Time",

        // Messaging
        "net.whatsapp.WhatsApp" to "WhatsApp",
        "net.whatsapp.WhatsAppSMB" to "WhatsApp Business",
        "org.telegram.Telegram" to "Telegram",
        "ph.telegra.Telegraph" to "Telegram",
        "com.facebook.Messenger" to "Messenger",
        "org.whispersystems.signal" to "Signal",
        "com.slack.Slack" to "Slack",
        "com.hammerandchisel.discord" to "Discord",

        // Social
        "com.atebits.Tweetie2" to "X",
        "com.burbn.instagram" to "Instagram",
        "com.facebook.Facebook" to "Facebook",
        "com.linkedin.LinkedIn" to "LinkedIn",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.toyopagroup.picaboo" to "Snapchat",
        "com.burbn.barcelona" to "Threads",
        "com.reddit.Reddit" to "Reddit",

        // Email & Productivity
        "com.google.Gmail" to "Gmail",
        "com.microsoft.Office.Outlook" to "Outlook",
        "com.google.calendar" to "Google Calendar",
        "notion.id" to "Notion",
        "com.grammarly.keyboard" to "Grammarly",

        // Google Apps
        "com.google.GoogleMobile" to "Google",
        "com.google.Maps" to "Google Maps",
        "com.google.Drive" to "Google Drive",
        "com.google.Photos" to "Google Photos",
        "com.google.photos" to "Google Photos",
        "com.google.Home" to "Google Home",
        "com.google.chrome.ios" to "Chrome",
        "com.google.ios.youtube" to "YouTube",

        // Entertainment & Media
        "com.spotify.client" to "Spotify",
        "com.shazam.Shazam" to "Shazam",

        // Ride-sharing & Delivery
        "com.ubercab.UberClient" to "Uber",
        "com.ubercab.UberEats" to "Uber Eats",

        // Finance & Banking
        "au.com.westpac.ConsultWPC" to "Westpac",
        "au.com.westpac.banking" to "Westpac",
        "com.stake.stake" to "Stake",
        "au.com.hellostake" to "Stake",
        "com.afterpay.afterpay-consumer" to "Afterpay",

        // Health & Fitness
        "com.anytimefitness.club" to "Anytime Fitness",
        "com.anytimefitness.atfmobile" to "Anytime Fitness",
        "au.com.hotdoc.app" to "HotDoc",
        "com.hotdoc.patient" to "HotDoc",

        // Telecom
        "com.jio.myjio" to "Jio",
        "com.ril.ajio" to "Jio",

        // Shopping & Services
        "au.com.auspost" to "AusPost",
        "com.auspost.MyPost" to "AusPost",

        // Smart Home
        "com.philips.hue.gen4" to "Hue",
        "com.signify.hue.blue" to "Hue",

        // Gaming
        "com.microsoft.smartglass" to "Xbox",
        "com.microsoft.xboxapp" to "Xbox",

        // VPN
        "com.surfshark.vpnclient" to "Surfshark",

        // Other
        "com.producthunt.ProductHuntApp" to "Product Hunt",
        "com.github.stormcrow" to "GitHub",
    )
}

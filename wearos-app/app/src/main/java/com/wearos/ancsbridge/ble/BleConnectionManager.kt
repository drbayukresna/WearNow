package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import com.wearos.ancsbridge.ams.AmsManager
import com.wearos.ancsbridge.model.AppFilterManager
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.model.PairedDeviceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.LinkedList

/**
 * Manages the BLE GATT connection to an iPhone and the ANCS subscription lifecycle.
 * Modernized for Android 13+ (API 33-35).
 *
 * Flow: connect → bond → discover services → subscribe DS → subscribe NS → active
 */
@SuppressLint("MissingPermission")
class BleConnectionManager(private val context: Context) {

    companion object {
        private const val TAG = "BleConnectionManager"
        private const val MAX_RECONNECT_DELAY_MS = 120_000L
        private const val INITIAL_RECONNECT_DELAY_MS = 5_000L
        private const val TARGET_MTU = 512
        private const val MAX_SERVICE_DISCOVERY_RETRIES = 2
        private const val BALANCED_IDLE_RELAX_MS = 8_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val pairedDeviceStore = PairedDeviceStore(context)
    private val appFilterManager = AppFilterManager(context)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _notificationSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val notificationSourceEvents: SharedFlow<ByteArray> = _notificationSourceEvents.asSharedFlow()

    private val _dataSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val dataSourceEvents: SharedFlow<ByteArray> = _dataSourceEvents.asSharedFlow()

    private val _callStateEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
    val callStateEvents: SharedFlow<ByteArray> = _callStateEvents.asSharedFlow()

    // Battery level of the connected iPhone (0-100)
    private val _iphoneBatteryLevel = MutableStateFlow<Int?>(null)
    val iphoneBatteryLevel: StateFlow<Int?> = _iphoneBatteryLevel.asStateFlow()

    // Apple Media Service (AMS) Controller
    val amsManager = AmsManager()

    private var gatt: BluetoothGatt? = null
    private var targetDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var boostPriorityJob: Job? = null
    private var postConnectReadsJob: Job? = null
    private var currentConnectionPriority: Int = -1
    private var reconnectDelay = INITIAL_RECONNECT_DELAY_MS
    private var autoReconnect = true

    // CCCD write queue — must serialize descriptor writes
    private val descriptorWriteQueue = LinkedList<Triple<BluetoothGattCharacteristic, BluetoothGattDescriptor, ByteArray>>()
    private var isWritingDescriptor = false

    private var serviceDiscoveryRetries = 0
    private var notificationSourceChar: BluetoothGattCharacteristic? = null
    private var controlPointChar: BluetoothGattCharacteristic? = null
    private var dataSourceChar: BluetoothGattCharacteristic? = null
    private var batteryLevelChar: BluetoothGattCharacteristic? = null
    private var amsRemoteCommandChar: BluetoothGattCharacteristic? = null
    private var amsEntityUpdateChar: BluetoothGattCharacteristic? = null
    private var amsEntityAttrChar: BluetoothGattCharacteristic? = null

    /**
     * Request a specific connection priority on the active GATT connection.
     * High priority (11.25-15ms): used for instant notification processing & incoming calls.
     * Balanced priority (30-50ms): used during normal active use.
     * Low power (100-125ms): maximizes smartwatch & iPhone battery during idle standby.
     */
    fun requestConnectionPriority(priority: Int) {
        val currentGatt = gatt ?: return
        if (currentConnectionPriority == priority) return
        try {
            val success = currentGatt.requestConnectionPriority(priority)
            if (success) {
                currentConnectionPriority = priority
            }
            val name = when (priority) {
                BluetoothGatt.CONNECTION_PRIORITY_HIGH -> "HIGH (11.25-15ms)"
                BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER -> "LOW_POWER (100-125ms)"
                else -> "BALANCED (30-50ms)"
            }
            Log.d(TAG, "requestConnectionPriority($name) -> $success")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request connection priority: ${e.message}")
        }
    }

    /**
     * Boosts BLE connection to HIGH priority for snappy notification/call response,
     * relaxes to BALANCED after durationMs, and drops to LOW_POWER standby after 8s idle.
     */
    fun boostConnectionPriority(durationMs: Long = 2500L) {
        requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        boostPriorityJob?.cancel()
        boostPriorityJob = scope.launch {
            delay(durationMs)
            requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            delay(BALANCED_IDLE_RELAX_MS)
            requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
        }
    }

    val bondStateReceiver = BondStateReceiver(
        onBonded = { device ->
            Log.i(TAG, "Bond completed, re-discovering services")
            val name = if (isTruncatedBleName(device.name ?: "")) "iPhone" else (device.name ?: "iPhone")
            pairedDeviceStore.saveDevice(device.address, name)
            pairedDeviceStore.setActiveDevice(device.address)
            scope.launch {
                delay(1000)
                gatt?.discoverServices()
            }
        },
        onBondFailed = { device ->
            Log.e(TAG, "Bond failed")
            _connectionState.value = ConnectionState.Error("Pairing failed")
            disconnect()
        }
    )

    private val gattCallback = GattCallback(
        onConnected = { gatt ->
            reconnectDelay = INITIAL_RECONNECT_DELAY_MS
            val displayName = if (isTruncatedBleName(gatt.device.name ?: "")) "iPhone" else (gatt.device.name ?: "iPhone")
            _connectionState.value = ConnectionState.Connecting(displayName)

            // Save to paired device store
            pairedDeviceStore.saveDevice(gatt.device.address, displayName)

            // Boost connection priority during negotiation & setup
            boostConnectionPriority(5000L)

            // Request higher MTU for less fragmentation
            gatt.requestMtu(TARGET_MTU)
        },
        onDisconnected = { gatt, status ->
            Log.i(TAG, "Disconnected, status=$status")
            _connectionState.value = ConnectionState.Disconnected()
            _iphoneBatteryLevel.value = null
            clearCharacteristics()
            gatt.close()
            this.gatt = null

            if (autoReconnect && targetDevice != null) {
                scheduleReconnect()
            }
        },
        onServicesDiscoveredCallback = { gatt, status ->
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                _connectionState.value = ConnectionState.Error("Service discovery failed")
                return@GattCallback
            }

            val ancsService = gatt.getService(AncsConstants.ANCS_SERVICE_UUID)
            if (ancsService == null) {
                if (gatt.device.bondState != BluetoothDevice.BOND_BONDED) {
                    Log.i(TAG, "ANCS not found, initiating bonding")
                    val bondDisplayName = if (isTruncatedBleName(gatt.device.name ?: "")) "iPhone" else (gatt.device.name ?: "iPhone")
                    _connectionState.value = ConnectionState.Bonding(bondDisplayName)
                    gatt.device.createBond()
                } else {
                    serviceDiscoveryRetries++
                    if (serviceDiscoveryRetries <= MAX_SERVICE_DISCOVERY_RETRIES) {
                        Log.w(TAG, "Bonded but ANCS not found, retry $serviceDiscoveryRetries/$MAX_SERVICE_DISCOVERY_RETRIES")
                        scope.launch {
                            gatt.disconnect()
                            delay(2000)
                            connect(gatt.device, autoReconnect = false)
                        }
                    } else {
                        Log.e(TAG, "ANCS not found after $MAX_SERVICE_DISCOVERY_RETRIES retries — not an iPhone?")
                        _connectionState.value = ConnectionState.Error("Not an iPhone (no ANCS)")
                        scope.launch {
                            gatt.disconnect()
                            gatt.close()
                            this@BleConnectionManager.gatt = null
                        }
                    }
                }
                return@GattCallback
            }

            Log.i(TAG, "ANCS service found!")
            serviceDiscoveryRetries = 0

            if (notificationSourceChar != null && dataSourceChar != null) {
                Log.i(TAG, "ANCS already subscribed, checking companion & battery services")
                schedulePostConnectReads()
                return@GattCallback
            }

            notificationSourceChar = ancsService.getCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
            controlPointChar = ancsService.getCharacteristic(AncsConstants.CONTROL_POINT_UUID)
            dataSourceChar = ancsService.getCharacteristic(AncsConstants.DATA_SOURCE_UUID)

            if (notificationSourceChar == null || dataSourceChar == null) {
                Log.e(TAG, "Missing ANCS characteristics")
                _connectionState.value = ConnectionState.Error("ANCS characteristics missing")
                return@GattCallback
            }

            // Check standard Battery Service (0x180F)
            val batteryService = gatt.getService(AncsConstants.BATTERY_SERVICE_UUID)
            if (batteryService != null) {
                batteryLevelChar = batteryService.getCharacteristic(AncsConstants.BATTERY_LEVEL_CHAR_UUID)
            }

            // Check Apple Media Service (AMS - 0x89D3)
            val amsService = gatt.getService(AncsConstants.AMS_SERVICE_UUID)
            if (amsService != null) {
                Log.i(TAG, "Apple Media Service (AMS) found!")
                amsRemoteCommandChar = amsService.getCharacteristic(AncsConstants.AMS_REMOTE_COMMAND_UUID)
                amsEntityUpdateChar = amsService.getCharacteristic(AncsConstants.AMS_ENTITY_UPDATE_UUID)
                amsEntityAttrChar = amsService.getCharacteristic(AncsConstants.AMS_ENTITY_ATTRIBUTE_UUID)
                if (appFilterManager.isAmsEnabled) {
                    amsManager.setup(gatt, amsRemoteCommandChar, amsEntityUpdateChar, amsEntityAttrChar)
                } else {
                    Log.i(TAG, "AMS disabled by user power preference; skipping setup")
                }
            }

            // Subscribe to Data Source FIRST (Apple recommendation), then Notification Source
            subscribeToCharacteristic(dataSourceChar!!)
        },
        onNotificationSourceChanged = { data ->
            _notificationSourceEvents.tryEmit(data)
        },
        onDataSourceChanged = { data ->
            _dataSourceEvents.tryEmit(data)
        },
        onDescriptorWritten = { descriptor, status ->
            isWritingDescriptor = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Descriptor write failed: $status for ${descriptor.characteristic.uuid}")
                processDescriptorWriteQueue()
                return@GattCallback
            }

            val charUuid = descriptor.characteristic.uuid
            when (charUuid) {
                AncsConstants.DATA_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Data Source, now subscribing to Notification Source")
                    notificationSourceChar?.let { subscribeToCharacteristic(it) }
                }
                AncsConstants.NOTIFICATION_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Notification Source — ANCS session active!")
                    val deviceName = resolveDeviceName()
                    _connectionState.value = ConnectionState.Connected(deviceName)

                    // Enqueue remaining optional CCCD subscriptions strictly one by one
                    batteryLevelChar?.let { subscribeToCharacteristic(it) }
                    if (appFilterManager.isAmsEnabled) {
                        amsEntityUpdateChar?.let { subscribeToCharacteristic(it) }
                    }
                    subscribeToCallState()

                    // Run non-urgent characteristic reads sequentially AFTER all descriptor writes finish
                    schedulePostConnectReads()
                }
                AncsConstants.AMS_ENTITY_UPDATE_UUID -> {
                    if (appFilterManager.isAmsEnabled) {
                        Log.i(TAG, "Subscribed to AMS Entity Update, registering track & player listeners")
                        scope.launch {
                            while (isWritingDescriptor || descriptorWriteQueue.isNotEmpty()) {
                                delay(120)
                            }
                            delay(250)
                            writeAmsSubscription(amsManager.subscribeToUpdates())
                            delay(250)
                            writeAmsSubscription(amsManager.subscribeToPlayerUpdates())
                        }
                    }
                }
            }

            processDescriptorWriteQueue()
        },
        onCharacteristicWritten = { characteristic, status ->
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Characteristic write failed: $status for ${characteristic.uuid}")
            }
        },
        onMtuChanged = { mtu, status ->
            Log.i(TAG, "MTU negotiated: $mtu (status=$status)")
            gatt?.discoverServices()
        },
        onCharacteristicReadCallback = { characteristic, value ->
            onCharacteristicRead(characteristic.uuid, value)
        },
        onCallStateChanged = { data ->
            _callStateEvents.tryEmit(data)
        },
        onAmsEntityUpdate = { data ->
            amsManager.onEntityUpdate(data)
        }
    )

    fun connect(device: BluetoothDevice, autoReconnect: Boolean = true, useAutoConnect: Boolean = false) {
        val currentState = _connectionState.value
        if (gatt != null && gatt?.device?.address == device.address &&
            (currentState is ConnectionState.Connected || currentState is ConnectionState.Connecting)) {
            Log.d(TAG, "Already connected/connecting to ${device.address}, skipping")
            return
        }

        reconnectJob?.cancel()
        this.autoReconnect = autoReconnect
        this.targetDevice = device
        this.serviceDiscoveryRetries = 0

        _connectionState.value = ConnectionState.Connecting(if (isTruncatedBleName(device.name ?: "")) "iPhone" else (device.name ?: "iPhone"))

        gatt?.close()
        gatt = device.connectGatt(
            context,
            useAutoConnect,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE
        )
    }

    fun reconnect(device: BluetoothDevice) {
        val isBonded = device.bondState == BluetoothDevice.BOND_BONDED
        Log.i(TAG, "Attempting reconnect to ${device.address} (autoConnect=$isBonded)")
        connect(device, autoReconnect = true, useAutoConnect = isBonded)
    }

    /**
     * Modernized write to ANCS Control Point (API 33-35 compatible)
     */
    fun writeControlPoint(data: ByteArray): Boolean {
        val gatt = this.gatt ?: return false
        val char = controlPointChar ?: return false

        boostConnectionPriority(2500L)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(char, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            char.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(char)
        }
    }

    private var cachedDeviceName: String? = null

    private fun resolveDeviceName(): String {
        cachedDeviceName?.let { return it }

        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        val bondedName = adapter?.bondedDevices?.firstOrNull { it.address == targetDevice?.address }?.name
        if (!bondedName.isNullOrBlank() && !isTruncatedBleName(bondedName)) {
            return bondedName
        }

        val deviceName = targetDevice?.name
        if (!deviceName.isNullOrBlank() && !isTruncatedBleName(deviceName)) {
            return deviceName
        }

        return "iPhone"
    }

    private fun isTruncatedBleName(name: String): Boolean {
        val lower = name.lowercase().trim()
        val truncatedPrefixes = listOf("ancsbrid", "wearbrid", "wearnow", "appletowe", "wearos")
        return truncatedPrefixes.any { lower.startsWith(it) } || lower == "iphone"
    }

    private fun readGapDeviceName() {
        val gatt = this.gatt ?: return
        val gapServiceUuid = java.util.UUID.fromString("00001800-0000-1000-8000-00805F9B34FB")
        val deviceNameCharUuid = java.util.UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
        val gapService = gatt.getService(gapServiceUuid) ?: return
        val nameChar = gapService.getCharacteristic(deviceNameCharUuid) ?: return
        gatt.readCharacteristic(nameChar)
        Log.i(TAG, "Reading GAP Device Name characteristic")
    }

    private fun onCharacteristicRead(uuid: java.util.UUID, value: ByteArray) {
        val deviceNameCharUuid = java.util.UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
        if (uuid == deviceNameCharUuid) {
            val name = String(value, Charsets.UTF_8).trim()
            if (name.isNotBlank() && !isTruncatedBleName(name)) {
                cachedDeviceName = name
                Log.i(TAG, "GAP Device Name resolved: $name")
                _connectionState.value = ConnectionState.Connected(name)
                onDeviceNameResolved?.invoke(name)
                targetDevice?.let { pairedDeviceStore.saveDevice(it.address, name) }
            }
        } else if (uuid == AncsConstants.BATTERY_LEVEL_CHAR_UUID) {
            if (value.isNotEmpty()) {
                val level = value[0].toInt() and 0xFF
                _iphoneBatteryLevel.value = level
                Log.i(TAG, "iPhone Battery Level: $level%")
            }
        }
    }

    var onDeviceNameResolved: ((String) -> Unit)? = null

    private fun readCompanionStatus() {
        val gatt = this.gatt ?: return
        val companionServiceUuid = java.util.UUID.fromString("A0E3D5B1-4C6F-4E8A-9B2D-7F1E3A5C8D0B")
        val statusCharUuid = java.util.UUID.fromString("A0E3D5B2-4C6F-4E8A-9B2D-7F1E3A5C8D0B")
        val service = gatt.getService(companionServiceUuid)
        if (service != null) {
            val char = service.getCharacteristic(statusCharUuid)
            if (char != null) {
                gatt.readCharacteristic(char)
                Log.i(TAG, "Reading companion status characteristic")
            }
        }
    }

    private fun schedulePostConnectReads() {
        postConnectReadsJob?.cancel()
        postConnectReadsJob = scope.launch {
            while (isWritingDescriptor || descriptorWriteQueue.isNotEmpty()) {
                delay(150)
            }
            delay(300)
            readGapDeviceName()
            delay(400)
            readCompanionStatus()
            delay(400)
            readBatteryLevel()
            delay(500)
            requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
        }
    }

    fun readBatteryLevel() {
        val gatt = this.gatt ?: return
        val char = batteryLevelChar ?: run {
            val service = gatt.getService(AncsConstants.BATTERY_SERVICE_UUID)
            service?.getCharacteristic(AncsConstants.BATTERY_LEVEL_CHAR_UUID)
        } ?: return

        gatt.readCharacteristic(char)
        Log.i(TAG, "Reading Battery Level characteristic")
    }

    fun subscribeToCallState() {
        val gatt = this.gatt ?: return
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: return
        val char = service.getCharacteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID) ?: return
        subscribeToCharacteristic(char)
        Log.i(TAG, "Subscribing to call state characteristic")
    }

    /**
     * Modernized write to Quick Reply (API 33-35 compatible)
     */
    fun writeQuickReply(payload: String) {
        val gatt = this.gatt ?: run {
            Log.e(TAG, "writeQuickReply: no GATT connection")
            return
        }
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: companion service not found")
            return
        }
        val char = service.getCharacteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: quick reply characteristic not found")
            return
        }
        val data = payload.toByteArray(Charsets.UTF_8)
        boostConnectionPriority(2500L)
        val success = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(char, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            char.value = data
            @Suppress("DEPRECATION")
            char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(char)
        }
        Log.i(TAG, "writeQuickReply: wrote ${data.size} bytes, success=$success")
    }

    fun disconnect() {
        autoReconnect = false
        reconnectJob?.cancel()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        clearCharacteristics()
        targetDevice = null
        _connectionState.value = ConnectionState.Idle
    }

    fun getBondedIPhone(): BluetoothDevice? {
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter ?: return null

        val activeAddress = pairedDeviceStore.getActiveDeviceAddress()
        if (activeAddress != null) {
            val matching = adapter.bondedDevices?.firstOrNull { it.address.equals(activeAddress, ignoreCase = true) }
            if (matching != null) return matching
        }

        return adapter.bondedDevices?.firstOrNull { device ->
            val name = device.name ?: ""
            name.contains("iPhone", ignoreCase = true) ||
                name.contains("AncsBrid", ignoreCase = true) ||
                name.contains("AncsBridge", ignoreCase = true) ||
                name.contains("AppleToWe", ignoreCase = true) ||
                name.contains("AppleToWearOS", ignoreCase = true) ||
                name.contains("WearBridge", ignoreCase = true) ||
                name.contains("WearBrid", ignoreCase = true) ||
                name.contains("WearNow", ignoreCase = true)
        }
    }

    private fun subscribeToCharacteristic(characteristic: BluetoothGattCharacteristic) {
        val gatt = this.gatt ?: return
        gatt.setCharacteristicNotification(characteristic, true)
        enqueueDescriptorWrite(characteristic, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
    }

    private fun unsubscribeFromCharacteristic(characteristic: BluetoothGattCharacteristic) {
        val gatt = this.gatt ?: return
        gatt.setCharacteristicNotification(characteristic, false)
        enqueueDescriptorWrite(characteristic, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
    }

    private fun enqueueDescriptorWrite(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        val descriptor = characteristic.getDescriptor(AncsConstants.CCCD_UUID)
        if (descriptor == null) {
            Log.e(TAG, "CCCD not found for ${characteristic.uuid}")
            return
        }

        descriptorWriteQueue.add(Triple(characteristic, descriptor, value))
        if (!isWritingDescriptor) {
            processDescriptorWriteQueue()
        }
    }

    fun setAmsEnabled(enabled: Boolean) {
        appFilterManager.isAmsEnabled = enabled
        val currentGatt = gatt
        val entityChar = amsEntityUpdateChar
        if (!enabled) {
            amsManager.clear()
            if (currentGatt != null && entityChar != null) {
                unsubscribeFromCharacteristic(entityChar)
            }
            Log.i(TAG, "AMS disabled to save BLE traffic")
        } else if (currentGatt != null && entityChar != null) {
            amsManager.setup(currentGatt, amsRemoteCommandChar, entityChar, amsEntityAttrChar)
            subscribeToCharacteristic(entityChar)
            Log.i(TAG, "AMS re-enabled on active GATT session")
        }
    }

    private fun processDescriptorWriteQueue() {
        if (isWritingDescriptor || descriptorWriteQueue.isEmpty()) return
        val currentGatt = gatt ?: run {
            descriptorWriteQueue.clear()
            isWritingDescriptor = false
            return
        }
        val (characteristic, descriptor, value) = descriptorWriteQueue.poll() ?: return
        isWritingDescriptor = true

        val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            currentGatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            currentGatt.writeDescriptor(descriptor)
        }

        if (!initiated) {
            Log.w(TAG, "writeDescriptor busy for ${characteristic.uuid}, retrying shortly")
            isWritingDescriptor = false
            descriptorWriteQueue.addFirst(Triple(characteristic, descriptor, value))
            scope.launch {
                delay(250)
                processDescriptorWriteQueue()
            }
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            Log.i(TAG, "Scheduling reconnect in ${reconnectDelay}ms")
            delay(reconnectDelay)
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS)
            targetDevice?.let { reconnect(it) }
        }
    }

    /**
     * Write attribute subscription to AMS Entity Update characteristic
     */
    fun writeAmsSubscription(data: ByteArray): Boolean {
        val currentGatt = gatt ?: return false
        val char = amsEntityUpdateChar ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            currentGatt.writeCharacteristic(char, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            char.value = data
            @Suppress("DEPRECATION")
            currentGatt.writeCharacteristic(char)
        }
    }

    private fun clearCharacteristics() {
        notificationSourceChar = null
        controlPointChar = null
        dataSourceChar = null
        batteryLevelChar = null
        amsRemoteCommandChar = null
        amsEntityUpdateChar = null
        amsEntityAttrChar = null
        amsManager.clear()
        boostPriorityJob?.cancel()
        postConnectReadsJob?.cancel()
        currentConnectionPriority = -1
        descriptorWriteQueue.clear()
        isWritingDescriptor = false
    }

    fun destroy() {
        autoReconnect = false
        reconnectJob?.cancel()
        boostPriorityJob?.cancel()
        postConnectReadsJob?.cancel()
        currentConnectionPriority = -1
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }
}

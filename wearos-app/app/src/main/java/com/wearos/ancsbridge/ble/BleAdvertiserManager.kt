package com.wearos.ancsbridge.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Smartwatch BLE Peripheral & GATT Server Manager.
 *
 * Ensures Samsung Galaxy Watch 6 Classic is explicitly detected as a SMARTWATCH
 * on Apple iOS (iPhone):
 * 1. Advertises with ANCS Service Solicitation UUID (Apple ANCS requirement).
 * 2. Hosts GAP Service (0x1800) with Appearance Characteristic 0x2A01 = 0x00C2 (Smartwatch).
 * 3. Hosts Device Information Service (0x180A) with Model Number & Manufacturer.
 * 4. Enables direct 1-tap Bluetooth pairing from iPhone Settings > Bluetooth or Camera QR scan.
 */
@SuppressLint("MissingPermission")
class BleAdvertiserManager(private val context: Context) {

    companion object {
        private const val TAG = "BleAdvertiserManager"

        // Standard Bluetooth SIG UUIDs
        val GAP_SERVICE_UUID: UUID = UUID.fromString("00001800-0000-1000-8000-00805F9B34FB")
        val GAP_DEVICE_NAME_UUID: UUID = UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
        val GAP_APPEARANCE_UUID: UUID = UUID.fromString("00002A01-0000-1000-8000-00805F9B34FB")

        val DIS_SERVICE_UUID: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
        val DIS_MODEL_NUMBER_UUID: UUID = UUID.fromString("00002A24-0000-1000-8000-00805F9B34FB")
        val DIS_MANUFACTURER_UUID: UUID = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")

        // Bluetooth SIG Appearance Code: Smartwatch = 0x00C2 (194)
        // Little Endian: 0xC2, 0x00
        val APPEARANCE_SMARTWATCH = byteArrayOf(0xC2.toByte(), 0x00.toByte())
        const val DEFAULT_DEVICE_NAME = "Galaxy Watch 6 Classic"
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _deviceName = MutableStateFlow(DEFAULT_DEVICE_NAME)
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _statusText = MutableStateFlow("Siap dipasangkan")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    var onDeviceConnected: ((BluetoothDevice) -> Unit)? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            _isAdvertising.value = true
            _statusText.value = "Smartwatch aktif memancar (BLE Transmit)"
            Log.i(TAG, "BLE Smartwatch advertising started successfully as '${_deviceName.value}' (Appearance: 0x00C2)")
        }

        override fun onStartFailure(errorCode: Int) {
            _isAdvertising.value = false
            val errorMsg = when (errorCode) {
                AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "Ukuran paket data terlalu besar"
                AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Batas advertiser tercapai"
                AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "Transmisi sudah berjalan"
                AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "Internal error driver Bluetooth"
                AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "Perangkat tidak mendukung BLE transmit"
                else -> "Kode error $errorCode"
            }
            _statusText.value = "Gagal transmit: $errorMsg"
            Log.e(TAG, "BLE Advertising failed: $errorMsg (code $errorCode)")
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.d(TAG, "GATT Server connection state change: device=${device.address}, status=$status, newState=$newState")
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                Log.i(TAG, "iPhone connected to GATT Server: ${device.address}")
                _statusText.value = "iPhone terhubung! Melakukan pairing..."
                onDeviceConnected?.invoke(device)
                stopAdvertising()
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                Log.i(TAG, "iPhone disconnected from GATT Server")
                if (_isAdvertising.value) {
                    _statusText.value = "Siap dipasangkan"
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            Log.d(TAG, "Read request for char: ${characteristic.uuid}")
            when (characteristic.uuid) {
                GAP_APPEARANCE_UUID -> {
                    // Return 0x00C2: Tells iOS this is an authentic SMARTWATCH!
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, APPEARANCE_SMARTWATCH)
                }
                GAP_DEVICE_NAME_UUID -> {
                    val nameBytes = _deviceName.value.toByteArray(StandardCharsets.UTF_8)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, nameBytes)
                }
                DIS_MODEL_NUMBER_UUID -> {
                    val modelBytes = "Galaxy Watch 6 Classic".toByteArray(StandardCharsets.UTF_8)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, modelBytes)
                }
                DIS_MANUFACTURER_UUID -> {
                    val mfgBytes = "Samsung Electronics".toByteArray(StandardCharsets.UTF_8)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, mfgBytes)
                }
                else -> {
                    val value = characteristic.value ?: ByteArray(0)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                }
            }
        }
    }

    /**
     * Checks if all required runtime permissions for BLE advertising are granted.
     */
    fun hasRequiredPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasAdvertise = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
            val hasConnect = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            return hasAdvertise && hasConnect
        }
        return true
    }

    /**
     * Start Advertising as a Smartwatch Peripheral with ANCS Service Solicitation.
     * Complies strictly with the 31-byte BLE advertising limit.
     */
    fun startAdvertising(name: String = DEFAULT_DEVICE_NAME) {
        if (!hasRequiredPermissions()) {
            Log.w(TAG, "Cannot start advertising: BLUETOOTH_ADVERTISE or BLUETOOTH_CONNECT permission not granted")
            _statusText.value = "Izin Bluetooth Transmit belum diberikan"
            return
        }

        val currentAdapter = adapter ?: run {
            _statusText.value = "Bluetooth tidak tersedia"
            return
        }
        if (!currentAdapter.isEnabled) {
            _statusText.value = "Bluetooth tidak aktif"
            return
        }

        advertiser = currentAdapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            Log.e(TAG, "BLE Advertiser not supported on this device")
            _statusText.value = "BLE Advertiser tidak didukung"
            return
        }

        _deviceName.value = name
        try {
            currentAdapter.name = name
        } catch (_: Exception) {}

        setupGattServer()

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(180_000) // Auto-stop after 3 minutes to prevent radio drain
            .build()

        // Main Advertising Packet: STRICTLY <= 31 BYTES
        // Flags (3 bytes) + ANCS Solicitation (18 bytes) = 21 bytes total
        val dataBuilder = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceSolicitationUuid(ParcelUuid(AncsConstants.ANCS_SERVICE_UUID))
            .build()

        // Scan Response Packet: Complete Local Name (24 bytes <= 31 bytes)
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}

        try {
            advertiser?.startAdvertising(settings, dataBuilder, scanResponse, advertiseCallback)
            Log.i(TAG, "Started BLE Smartwatch advertising (21-byte payload, Appearance: 0x00C2)")
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting advertising: ${e.message}")
            _statusText.value = "Izin Bluetooth Transmit diperlukan"
        } catch (e: Exception) {
            Log.e(TAG, "Error starting advertising: ${e.message}")
            _statusText.value = "Gagal memancar: ${e.message}"
        }
    }

    fun stopAdvertising() {
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}
        try {
            gattServer?.close()
        } catch (_: Exception) {}
        gattServer = null
        _isAdvertising.value = false
        _statusText.value = "Advertising dimatikan"
        Log.i(TAG, "BLE Smartwatch advertising stopped")
    }

    private fun setupGattServer() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                Log.w(TAG, "Cannot setup GATT Server: BLUETOOTH_CONNECT not granted")
                return
            }
        }
        try {
            gattServer?.close()
            gattServer = bluetoothManager.openGattServer(context, gattServerCallback) ?: return

            // 1. GAP Service (0x1800) with Smartwatch Appearance (0x2A01)
            val gapService = BluetoothGattService(GAP_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val deviceNameChar = BluetoothGattCharacteristic(
                GAP_DEVICE_NAME_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            ).apply {
                value = _deviceName.value.toByteArray(StandardCharsets.UTF_8)
            }
            val appearanceChar = BluetoothGattCharacteristic(
                GAP_APPEARANCE_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            ).apply {
                // 0x00C2 = Smartwatch Appearance
                value = APPEARANCE_SMARTWATCH
            }
            gapService.addCharacteristic(deviceNameChar)
            gapService.addCharacteristic(appearanceChar)
            gattServer?.addService(gapService)

            // 2. Device Information Service (0x180A)
            val disService = BluetoothGattService(DIS_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val modelChar = BluetoothGattCharacteristic(
                DIS_MODEL_NUMBER_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            ).apply {
                value = "Galaxy Watch 6 Classic".toByteArray(StandardCharsets.UTF_8)
            }
            val mfgChar = BluetoothGattCharacteristic(
                DIS_MANUFACTURER_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            ).apply {
                value = "Samsung Electronics".toByteArray(StandardCharsets.UTF_8)
            }
            disService.addCharacteristic(modelChar)
            disService.addCharacteristic(mfgChar)
            gattServer?.addService(disService)

            // 3. Companion Service with Quick Reply & Call State
            val compService = BluetoothGattService(AncsConstants.COMPANION_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val qrChar = BluetoothGattCharacteristic(
                AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            val callChar = BluetoothGattCharacteristic(
                AncsConstants.CALL_STATE_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            compService.addCharacteristic(qrChar)
            compService.addCharacteristic(callChar)
            gattServer?.addService(compService)

            Log.i(TAG, "GATT Server initialized with GAP Appearance=Smartwatch (0x00C2)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to setup GATT Server: ${e.message}")
        }
    }
}

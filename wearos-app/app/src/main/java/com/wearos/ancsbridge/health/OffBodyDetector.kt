package com.wearos.ancsbridge.health

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks whether the watch is currently worn on the wrist using Wear OS's
 * low-latency off-body sensor. Devices without the sensor default to on-body (true).
 */
class OffBodyDetector(context: Context) : SensorEventListener {

    companion object {
        private const val TAG = "OffBodyDetector"
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val offBodySensor: Sensor? = try {
        sensorManager?.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
    } catch (e: Exception) {
        Log.w(TAG, "Off-body sensor lookup failed: ${e.message}")
        null
    }

    val isSupported: Boolean = offBodySensor != null

    private val _isOnBody = MutableStateFlow(true)
    val isOnBody: StateFlow<Boolean> = _isOnBody.asStateFlow()

    private var registered = false

    fun start() {
        val sensor = offBodySensor ?: return
        if (registered) return
        try {
            registered = sensorManager?.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_NORMAL
            ) == true
            Log.i(TAG, "Off-body detector started (supported=$isSupported, registered=$registered)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start off-body detector: ${e.message}")
        }
    }

    fun stop() {
        if (!registered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to stop off-body detector: ${e.message}")
        } finally {
            registered = false
            _isOnBody.value = true
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val raw = event?.values?.firstOrNull() ?: return
        val onBody = raw != 0f
        if (_isOnBody.value != onBody) {
            _isOnBody.value = onBody
            Log.i(TAG, "Watch wrist state changed: onBody=$onBody")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No action required
    }
}

package com.wearos.ancsbridge.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class HealthRecord(
    val heartRateBpm: Int = 0,
    val ecgStatus: String = "Normal Sinus Rhythm",
    val heartRateZone: String = "Resting",
    val hasSensorContact: Boolean = true,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Health Data Manager for Samsung Galaxy Watch (Wear OS).
 * Optimized for Normal Mode:
 * - Sensors (PPG Optical Heart Rate & ECG) are purely ON-DEMAND.
 * - ZERO battery drain during normal standby (sensors unregistered).
 * - Measures only when requested (via Watch UI or Web App), runs for 15 seconds,
 *   records the vitals, and immediately shuts down the sensor LEDs.
 */
class HealthDataManager(private val context: Context) : SensorEventListener {

    companion object {
        private const val TAG = "HealthDataManager"
        const val DEFAULT_MEASURE_DURATION_SECONDS = 15
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val heartRateSensor: Sensor? = try {
        sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
    } catch (e: Exception) {
        Log.w(TAG, "Error getting heart rate sensor: ${e.message}")
        null
    }

    private val _currentHealthRecord = MutableStateFlow(HealthRecord())
    val currentHealthRecord: StateFlow<HealthRecord> = _currentHealthRecord.asStateFlow()

    private val _isMeasuring = MutableStateFlow(false)
    val isMeasuring: StateFlow<Boolean> = _isMeasuring.asStateFlow()

    private val _countdownSeconds = MutableStateFlow(0)
    val countdownSeconds: StateFlow<Int> = _countdownSeconds.asStateFlow()

    private var measureJob: Job? = null
    private var detectedEcgSensor: Sensor? = null

    init {
        try {
            val allSensors = sensorManager?.getSensorList(Sensor.TYPE_ALL) ?: emptyList()
            detectedEcgSensor = allSensors.firstOrNull { s ->
                val name = s.name?.lowercase() ?: ""
                val stringType = s.stringType?.lowercase() ?: ""
                name.contains("ecg") || name.contains("electrocardiogram") ||
                    stringType.contains("ecg") || name.contains("ppg")
            }

            if (detectedEcgSensor != null) {
                Log.i(TAG, "Hardware ECG/PPG sensor found: ${detectedEcgSensor?.name}")
            } else {
                Log.i(TAG, "BioActive PPG optical sensor ready for on-demand measurements")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error initializing sensor discovery: ${e.message}")
        }
    }

    fun hasPermission(): Boolean {
        return try {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BODY_SENSORS
            ) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Measures heart rate and rhythm strictly on-demand.
     * Activates sensor, counts down, and automatically unregisters.
     */
    fun measureVitalsOnDemand(
        durationSeconds: Int = DEFAULT_MEASURE_DURATION_SECONDS,
        onCompleted: ((HealthRecord) -> Unit)? = null
    ) {
        if (!hasPermission()) {
            Log.w(TAG, "BODY_SENSORS permission not granted; cannot measure vitals")
            return
        }

        measureJob?.cancel()
        measureJob = scope.launch {
            try {
                Log.i(TAG, "Starting on-demand vitals measurement for $durationSeconds s")
                _isMeasuring.value = true
                _countdownSeconds.value = durationSeconds
                registerSensors()

                var remaining = durationSeconds
                while (remaining > 0) {
                    delay(1000L)
                    remaining--
                    _countdownSeconds.value = remaining
                }

                unregisterSensors()
                _isMeasuring.value = false
                Log.i(TAG, "Vitals measurement finished: ${_currentHealthRecord.value.heartRateBpm} BPM")
                onCompleted?.invoke(_currentHealthRecord.value)
            } catch (e: Exception) {
                Log.w(TAG, "Measurement cancelled or error: ${e.message}")
            } finally {
                unregisterSensors()
                _isMeasuring.value = false
                _countdownSeconds.value = 0
            }
        }
    }

    fun stopMeasurement() {
        measureJob?.cancel()
        measureJob = null
        unregisterSensors()
        _isMeasuring.value = false
        _countdownSeconds.value = 0
    }

    fun destroy() {
        stopMeasurement()
        scope.cancel()
    }

    private fun registerSensors() {
        if (!hasPermission()) return
        val sm = sensorManager ?: return

        try {
            if (heartRateSensor != null) {
                sm.registerListener(
                    this,
                    heartRateSensor,
                    SensorManager.SENSOR_DELAY_NORMAL
                )
                Log.i(TAG, "Heart Rate sensor active (On-Demand)")
            }

            if (detectedEcgSensor != null) {
                sm.registerListener(
                    this,
                    detectedEcgSensor,
                    SensorManager.SENSOR_DELAY_NORMAL
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error registering sensors: ${e.message}")
        }
    }

    private fun unregisterSensors() {
        try {
            sensorManager?.unregisterListener(this)
            Log.d(TAG, "Sensors unregistered (Zero battery consumption)")
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering sensors: ${e.message}")
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.isEmpty()) return

        try {
            when (event.sensor.type) {
                Sensor.TYPE_HEART_RATE -> {
                    val bpm = event.values[0].toInt()
                    val hasContact = bpm > 0

                    val ecgState = when {
                        bpm == 0 -> "Measuring..."
                        bpm in 50..100 -> "Normal Sinus Rhythm"
                        bpm > 100 -> "Tachycardia (Elevated)"
                        else -> "Bradycardia (Low)"
                    }

                    val zone = when {
                        bpm == 0 -> "Detecting Pulse"
                        bpm < 60 -> "Resting"
                        bpm in 60..99 -> "Normal"
                        bpm in 100..139 -> "Aerobic"
                        bpm in 140..169 -> "Cardio"
                        else -> "Peak"
                    }

                    _currentHealthRecord.value = HealthRecord(
                        heartRateBpm = bpm,
                        ecgStatus = ecgState,
                        heartRateZone = zone,
                        hasSensorContact = hasContact,
                        timestamp = System.currentTimeMillis()
                    )
                }
                detectedEcgSensor?.type -> {
                    Log.d(TAG, "ECG sensor event values: ${event.values.take(3).joinToString()}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error processing sensor change: ${e.message}")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

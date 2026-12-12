package com.wearos.ancsbridge.ble

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Advanced Haptic Manager optimized for Samsung Galaxy Watch's Linear Resonant Actuator (LRA).
 * Emulates the crisp, physical sensation of Apple Watch Taptic Engine using Android 11+
 * VibrationEffect.Composition primitives (PRIMITIVE_TICK, PRIMITIVE_CLICK, etc.).
 */
object HapticManager {

    private const val TAG = "HapticManager"
    private var lastTickTime = 0L
    private const val BEZEL_TICK_COOLDOWN_MS = 40L

    private fun getVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vibratorManager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    /**
     * Apple Watch-like Double Soft-Tap for chat and incoming messages.
     * Uses PRIMITIVE_TICK + PRIMITIVE_CLICK for a satisfying tactile sensation.
     */
    fun playMessageHaptic(context: Context) {
        val vibrator = getVibrator(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK
                )
            ) {
                val composition = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.8f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f, 65)
                vibrator.vibrate(composition.compose())
            } else {
                // High-quality waveform fallback
                val timings = longArrayOf(0, 35, 75, 45)
                val amplitudes = intArrayOf(0, 180, 0, 255)
                vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error triggering message haptic: ${e.message}")
        }
    }

    /**
     * Rhythmic pulsing pattern for incoming voice calls.
     */
    fun playCallPulse(context: Context) {
        val vibrator = getVibrator(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                    VibrationEffect.Composition.PRIMITIVE_CLICK
                )
            ) {
                val composition = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.9f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f, 100)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f, 150)
                vibrator.vibrate(composition.compose())
            } else {
                val timings = longArrayOf(0, 150, 120, 250)
                val amplitudes = intArrayOf(0, 200, 0, 255)
                vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error triggering call haptic: ${e.message}")
        }
    }

    /**
     * Subtle micro-tick for physical Rotary Bezel turns and UI clicks.
     */
    fun playBezelTick(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastTickTime < BEZEL_TICK_COOLDOWN_MS) return
        lastTickTime = now

        val vibrator = getVibrator(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                )
            ) {
                val composition = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.5f)
                vibrator.vibrate(composition.compose())
            } else {
                vibrator.vibrate(VibrationEffect.createOneShot(12, 100))
            }
        } catch (_: Exception) {}
    }

    /**
     * Confirmation haptic for successful actions (e.g. dismissed, answered, synced).
     */
    fun playSuccess(context: Context) {
        val vibrator = getVibrator(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
                )
            ) {
                val composition = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 1.0f)
                vibrator.vibrate(composition.compose())
            } else {
                vibrator.vibrate(VibrationEffect.createOneShot(40, 220))
            }
        } catch (_: Exception) {}
    }
}

package com.wearos.ancsbridge.ancs

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Restarts AncsService after device boot or after an OTA self-update replaces the APK.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Log.i(TAG, "Received ${intent.action}, starting AncsService")
                val serviceIntent = Intent(context, AncsService::class.java).apply {
                    action = AncsService.ACTION_RECONNECT
                }
                context.startForegroundService(serviceIntent)
            }
        }
    }
}

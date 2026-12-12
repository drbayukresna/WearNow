package com.wearos.ancsbridge.ota

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import java.io.File

/**
 * Receives the installation session callback from Android's [PackageInstaller].
 * Must be triggered via a mutable [android.app.PendingIntent] so the system can
 * populate [PackageInstaller.EXTRA_STATUS] and [Intent.EXTRA_INTENT].
 */
class OtaInstallReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "OtaInstallReceiver"
        const val EXTRA_VERSION_NAME = "extra_version_name"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty()

        Log.i(TAG, "PackageInstaller status=$status msg='$statusMessage' version='$versionName'")

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmIntent)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to launch installer confirmation UI: ${e.message}")
                        OtaUpdateManager.onInstallError("Konfirmasi instalasi gagal dibuka: ${e.message}")
                    }
                } else {
                    OtaUpdateManager.onInstallError("Sistem meminta konfirmasi, tetapi intent tidak tersedia.")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                cleanupOtaApk(context)
                OtaUpdateManager.onInstallSuccess(versionName)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                OtaUpdateManager.onInstallError("Instalasi dibatalkan oleh pengguna.")
            }
            PackageInstaller.STATUS_FAILURE_BLOCKED -> {
                OtaUpdateManager.onInstallError("Instalasi diblokir oleh sistem atau izin belum aktif.")
            }
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                cleanupOtaApk(context)
                OtaUpdateManager.onInstallError(
                    "Gagal pasang: signature keystore APK berbeda atau versi tidak kompatibel ($statusMessage)."
                )
            }
            PackageInstaller.STATUS_FAILURE_INVALID -> {
                cleanupOtaApk(context)
                OtaUpdateManager.onInstallError("File APK tidak valid atau rusak ($statusMessage).")
            }
            PackageInstaller.STATUS_FAILURE_STORAGE -> {
                cleanupOtaApk(context)
                OtaUpdateManager.onInstallError("Penyimpanan jam penuh. Kosongkan ruang lalu coba lagi.")
            }
            else -> {
                OtaUpdateManager.onInstallError(
                    if (statusMessage.isNotBlank()) "Gagal memasang update: $statusMessage"
                    else "Gagal memasang update (kode status $status)."
                )
            }
        }
    }

    private fun cleanupOtaApk(context: Context) {
        runCatching {
            File(context.cacheDir, OtaUpdateManager.OTA_APK_FILE_NAME).delete()
        }
    }
}

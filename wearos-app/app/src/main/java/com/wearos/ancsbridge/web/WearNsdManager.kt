package com.wearos.ancsbridge.web

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/**
 * Network Service Discovery (NSD / Bonjour / mDNS) Manager.
 * Advertises the WearNow local HTTP server so that iPhone Safari
 * can easily discover and connect via http://wearnow.local:8080
 * without requiring the user to look up the smartwatch's local IP address.
 */
object WearNsdManager {

    private const val TAG = "WearNsdManager"
    private const val SERVICE_TYPE = "_http._tcp."
    private const val SERVICE_NAME = "WearNow"

    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var isRegistered = false

    fun registerService(context: Context, port: Int = 8080) {
        if (isRegistered) return

        try {
            nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return

            val serviceInfo = NsdServiceInfo().apply {
                serviceName = SERVICE_NAME
                serviceType = SERVICE_TYPE
                setPort(port)
            }

            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    isRegistered = true
                    Log.i(TAG, "mDNS / Bonjour registered: ${serviceInfo.serviceName} on port $port (http://wearnow.local:$port)")
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.e(TAG, "mDNS registration failed, error code: $errorCode")
                    isRegistered = false
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    Log.i(TAG, "mDNS service unregistered")
                    isRegistered = false
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.e(TAG, "mDNS unregistration failed: $errorCode")
                }
            }

            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start NSD registration: ${e.message}")
        }
    }

    fun unregisterService() {
        if (!isRegistered) return
        try {
            registrationListener?.let {
                nsdManager?.unregisterService(it)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering NSD: ${e.message}")
        } finally {
            isRegistered = false
            registrationListener = null
        }
    }
}

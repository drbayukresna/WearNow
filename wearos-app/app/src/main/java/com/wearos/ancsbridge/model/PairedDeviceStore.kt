package com.wearos.ancsbridge.model

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class SavedDevice(
    val address: String,
    val name: String,
    val lastConnected: Long = System.currentTimeMillis()
)

/**
 * Persists known/paired iOS devices so the user can easily switch
 * between multiple devices on Wear OS.
 */
class PairedDeviceStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "wearbridge_paired_devices"
        private const val KEY_DEVICES_JSON = "devices_json"
        private const val KEY_ACTIVE_DEVICE = "active_device_address"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSavedDevices(): List<SavedDevice> {
        val jsonStr = prefs.getString(KEY_DEVICES_JSON, null) ?: return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<SavedDevice>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    SavedDevice(
                        address = obj.getString("address"),
                        name = obj.getString("name"),
                        lastConnected = obj.optLong("lastConnected", 0L)
                    )
                )
            }
            list.sortedByDescending { it.lastConnected }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveDevice(address: String, name: String) {
        val existing = getSavedDevices().toMutableList()
        val index = existing.indexOfFirst { it.address.equals(address, ignoreCase = true) }
        val updated = SavedDevice(address = address, name = name, lastConnected = System.currentTimeMillis())

        if (index >= 0) {
            existing[index] = updated
        } else {
            existing.add(0, updated)
        }

        saveList(existing)
        setActiveDevice(address)
    }

    fun getActiveDeviceAddress(): String? {
        return prefs.getString(KEY_ACTIVE_DEVICE, null)
    }

    fun setActiveDevice(address: String) {
        prefs.edit().putString(KEY_ACTIVE_DEVICE, address).apply()
    }

    fun removeDevice(address: String) {
        val existing = getSavedDevices().filterNot { it.address.equals(address, ignoreCase = true) }
        saveList(existing)
        if (getActiveDeviceAddress().equals(address, ignoreCase = true)) {
            prefs.edit().remove(KEY_ACTIVE_DEVICE).apply()
        }
    }

    private fun saveList(devices: List<SavedDevice>) {
        val array = JSONArray()
        for (d in devices) {
            val obj = JSONObject().apply {
                put("address", d.address)
                put("name", d.name)
                put("lastConnected", d.lastConnected)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_DEVICES_JSON, array.toString()).apply()
    }
}

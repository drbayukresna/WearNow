package com.wearos.ancsbridge.ams

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.util.Log
import com.wearos.ancsbridge.ble.AncsConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets

data class MediaState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val appName: String = "Apple Music",
    val hasActiveMedia: Boolean = false
)

/**
 * Apple Media Service (AMS) Controller for Samsung Galaxy Watch.
 * Enables WearBridge to receive now-playing track/artist info from iPhone
 * and control playback (Play/Pause, Next, Prev, Volume) via BLE.
 */
@SuppressLint("MissingPermission")
class AmsManager {

    companion object {
        private const val TAG = "AmsManager"
    }

    private val _mediaState = MutableStateFlow(MediaState())
    val mediaState: StateFlow<MediaState> = _mediaState.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var remoteCommandChar: BluetoothGattCharacteristic? = null
    private var entityUpdateChar: BluetoothGattCharacteristic? = null
    private var entityAttrChar: BluetoothGattCharacteristic? = null

    fun setup(
        gatt: BluetoothGatt,
        remoteCommand: BluetoothGattCharacteristic?,
        entityUpdate: BluetoothGattCharacteristic?,
        entityAttr: BluetoothGattCharacteristic?
    ) {
        this.gatt = gatt
        this.remoteCommandChar = remoteCommand
        this.entityUpdateChar = entityUpdate
        this.entityAttrChar = entityAttr
        Log.i(TAG, "AMS characteristics initialized. Ready for media control.")
    }

    fun clear() {
        gatt = null
        remoteCommandChar = null
        entityUpdateChar = null
        entityAttrChar = null
        _mediaState.value = MediaState()
    }

    /**
     * Subscribe to AMS Entity Updates for Track (Title, Artist, Album) and Player (PlaybackInfo).
     */
    fun subscribeToUpdates(): ByteArray {
        // Track: Artist(0), Album(1), Title(2), Duration(3)
        // EntityID 2 = Track
        return byteArrayOf(
            AncsConstants.AMS_ENTITY_ID_TRACK,
            AncsConstants.AMS_TRACK_ATTR_TITLE,
            AncsConstants.AMS_TRACK_ATTR_ARTIST,
            AncsConstants.AMS_TRACK_ATTR_ALBUM
        )
    }

    fun subscribeToPlayerUpdates(): ByteArray {
        // Player: PlaybackInfo(1)
        // EntityID 0 = Player
        return byteArrayOf(
            AncsConstants.AMS_ENTITY_ID_PLAYER,
            AncsConstants.AMS_PLAYER_ATTR_PLAYBACK_INFO
        )
    }

    fun onEntityUpdate(data: ByteArray) {
        if (data.size < 3) return
        val entityId = data[0]
        val attrId = data[1]
        val entityFlags = data[2].toInt()
        val isTruncated = (entityFlags and 0x01) != 0

        val value = if (data.size > 3) {
            String(data, 3, data.size - 3, StandardCharsets.UTF_8).trim()
        } else ""

        Log.d(TAG, "AMS update entity=$entityId attr=$attrId value='$value'")

        when (entityId) {
            AncsConstants.AMS_ENTITY_ID_TRACK -> {
                when (attrId) {
                    AncsConstants.AMS_TRACK_ATTR_TITLE -> {
                        _mediaState.value = _mediaState.value.copy(
                            title = value,
                            hasActiveMedia = value.isNotBlank()
                        )
                    }
                    AncsConstants.AMS_TRACK_ATTR_ARTIST -> {
                        _mediaState.value = _mediaState.value.copy(artist = value)
                    }
                    AncsConstants.AMS_TRACK_ATTR_ALBUM -> {
                        _mediaState.value = _mediaState.value.copy(album = value)
                    }
                }
            }
            AncsConstants.AMS_ENTITY_ID_PLAYER -> {
                when (attrId) {
                    AncsConstants.AMS_PLAYER_ATTR_PLAYBACK_INFO -> {
                        // PlaybackInfo format: "PlaybackState,PlaybackRate,ElapsedTime"
                        // PlaybackState: 0=Paused, 1=Playing, 2=Rewinding, 3=FastForwarding
                        val parts = value.split(",")
                        val stateCode = parts.firstOrNull()?.toIntOrNull() ?: 0
                        val isPlaying = stateCode == 1
                        _mediaState.value = _mediaState.value.copy(
                            isPlaying = isPlaying,
                            hasActiveMedia = isPlaying || _mediaState.value.title.isNotBlank()
                        )
                    }
                    AncsConstants.AMS_PLAYER_ATTR_NAME -> {
                        _mediaState.value = _mediaState.value.copy(appName = value)
                    }
                }
            }
        }
    }

    fun sendRemoteCommand(commandId: Byte): Boolean {
        val currentGatt = gatt ?: return false
        val char = remoteCommandChar ?: return false
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                currentGatt.writeCharacteristic(
                    char,
                    byteArrayOf(commandId),
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
            } else {
                @Suppress("DEPRECATION")
                char.value = byteArrayOf(commandId)
                @Suppress("DEPRECATION")
                currentGatt.writeCharacteristic(char)
            }
            Log.i(TAG, "Sent AMS remote command: $commandId")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send AMS command $commandId: ${e.message}")
            return false
        }
    }

    fun togglePlayPause() = sendRemoteCommand(AncsConstants.AMS_CMD_TOGGLE_PLAY_PAUSE)
    fun nextTrack() = sendRemoteCommand(AncsConstants.AMS_CMD_NEXT_TRACK)
    fun previousTrack() = sendRemoteCommand(AncsConstants.AMS_CMD_PREVIOUS_TRACK)
    fun volumeUp() = sendRemoteCommand(AncsConstants.AMS_CMD_VOLUME_UP)
    fun volumeDown() = sendRemoteCommand(AncsConstants.AMS_CMD_VOLUME_DOWN)
}

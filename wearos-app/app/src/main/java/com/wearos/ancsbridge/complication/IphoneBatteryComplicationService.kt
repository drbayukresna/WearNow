package com.wearos.ancsbridge.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ui.MainActivity

/**
 * Watch Face Complication providing live iPhone Battery Level on Samsung Galaxy Watch.
 */
class IphoneBatteryComplicationService : SuspendingComplicationDataSourceService() {

    companion object {
        fun requestUpdate(context: Context) {
            try {
                val component = ComponentName(context, IphoneBatteryComplicationService::class.java)
                val requester = ComplicationDataSourceUpdateRequester.create(context, component)
                requester.requestUpdateAll()
            } catch (_: Exception) {}
        }
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val batteryLevel = AncsService.sharedBatteryLevel.value
        val hasBattery = batteryLevel != null && batteryLevel in 0..100
        val textValue = if (hasBattery) "$batteryLevel%" else "--%"
        val tapIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return when (request.complicationType) {
            ComplicationType.SHORT_TEXT -> {
                ShortTextComplicationData.Builder(
                    text = PlainComplicationText.Builder(textValue).build(),
                    contentDescription = PlainComplicationText.Builder("iPhone Battery $textValue").build()
                )
                    .setTitle(PlainComplicationText.Builder("iPhone").build())
                    .setTapAction(tapIntent)
                    .build()
            }
            ComplicationType.RANGED_VALUE -> {
                val value = (batteryLevel ?: 0).toFloat().coerceIn(0f, 100f)
                RangedValueComplicationData.Builder(
                    value = value,
                    min = 0f,
                    max = 100f,
                    contentDescription = PlainComplicationText.Builder("iPhone Battery $textValue").build()
                )
                    .setText(PlainComplicationText.Builder(textValue).build())
                    .setTitle(PlainComplicationText.Builder("iPhone").build())
                    .setTapAction(tapIntent)
                    .build()
            }
            else -> null
        }
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val tapIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return when (type) {
            ComplicationType.SHORT_TEXT -> {
                ShortTextComplicationData.Builder(
                    text = PlainComplicationText.Builder("85%").build(),
                    contentDescription = PlainComplicationText.Builder("iPhone Battery 85%").build()
                )
                    .setTitle(PlainComplicationText.Builder("iPhone").build())
                    .setTapAction(tapIntent)
                    .build()
            }
            ComplicationType.RANGED_VALUE -> {
                RangedValueComplicationData.Builder(
                    value = 85f,
                    min = 0f,
                    max = 100f,
                    contentDescription = PlainComplicationText.Builder("iPhone Battery 85%").build()
                )
                    .setText(PlainComplicationText.Builder("85%").build())
                    .setTitle(PlainComplicationText.Builder("iPhone").build())
                    .setTapAction(tapIntent)
                    .build()
            }
            else -> null
        }
    }
}

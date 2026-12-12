package com.wearos.ancsbridge.tile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.concurrent.futures.ResolvableFuture
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.ui.MainActivity

/**
 * Wear OS Tile providing at-a-glance status of iPhone Bridge on Samsung Galaxy Watch.
 * Swipe left/right from Watch Face to see connection status, iPhone battery, and BPM.
 */
class WearBridgeTileService : TileService() {

    companion object {
        private const val RESOURCES_VERSION = "1"
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val connState = AncsService.sharedConnectionState.value
        val battery = AncsService.sharedBatteryLevel.value
        val health = AncsService.sharedHealthRecord.value

        val isConnected = connState is ConnectionState.Connected
        val devName = if (isConnected) (connState as ConnectionState.Connected).deviceName ?: "iPhone" else "iPhone"

        val openAppAction = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .build()
            )
            .build()

        val clickModifier = ModifiersBuilders.Modifiers.Builder()
            .setClickable(
                ModifiersBuilders.Clickable.Builder()
                    .setOnClick(openAppAction)
                    .build()
            )
            .build()

        val columnBuilder = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(clickModifier)

        // Title
        columnBuilder.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText("WearNow")
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(14f))
                        .setColor(ColorBuilders.argb(0xFF60A5FA.toInt()))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .build()
                )
                .build()
        )

        // Status
        val statusColor = if (isConnected) 0xFF10B981.toInt() else 0xFFEF4444.toInt()
        val statusText = if (isConnected) "● Connected ($devName)" else "○ Disconnected"
        columnBuilder.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(statusText)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(11f))
                        .setColor(ColorBuilders.argb(statusColor))
                        .build()
                )
                .build()
        )

        // Battery
        val batteryText = if (battery != null) "🔋 iPhone: $battery%" else "🔋 iPhone: --%"
        columnBuilder.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(batteryText)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(12f))
                        .setColor(ColorBuilders.argb(0xFFFFFFFF.toInt()))
                        .build()
                )
                .build()
        )

        // Vitals
        val bpmText = if (health.heartRateBpm > 0) "❤️ ${health.heartRateBpm} BPM" else "❤️ -- BPM"
        columnBuilder.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(bpmText)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(11f))
                        .setColor(ColorBuilders.argb(0xFFF87171.toInt()))
                        .build()
                )
                .build()
        )

        // Layout
        val layout = LayoutElementBuilders.Layout.Builder()
            .setRoot(columnBuilder.build())
            .build()

        val timeline = TimelineBuilders.Timeline.Builder()
            .addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setLayout(layout)
                    .build()
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(timeline)
            .setFreshnessIntervalMillis(0L) // On-demand refresh only when viewed (prevents 1,440 wakeups/day)
            .build()

        val future = ResolvableFuture.create<TileBuilders.Tile>()
        future.set(tile)
        return future
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val resources = ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .build()
        val future = ResolvableFuture.create<ResourceBuilders.Resources>()
        future.set(resources)
        return future
    }
}

package com.podrecorder.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Chip
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.Colors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor

/**
 * Simple Wear OS Tile for one-swipe access to PodRecorder when idle or recording.
 */
class PodRecorderTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> {
        val recState = WearRecordingService.state.value
        val isActive = recState.phase != RecorderPhase.IDLE
        val label = if (isActive) {
            if (recState.phase == RecorderPhase.PAUSED) "Paused" else "Recording"
        } else {
            "PodRecorder"
        }
        val ctaText = if (isActive) "Open" else "Record"
        val ctaBg = if (isActive) COLOR_BLUE else COLOR_CRIMSON

        val launchClickable = ModifiersBuilders.Clickable.Builder()
            .setId("open_podrecorder")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName(MainActivity::class.java.name)
                            .build(),
                    )
                    .build(),
            )
            .build()

        val deviceParams = requestParams.deviceConfiguration
        val layout = PrimaryLayout.Builder(deviceParams)
            .setPrimaryLabelTextContent(
                Text.Builder(this, label)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(COLOR_WHITE))
                    .build(),
            )
            .setContent(
                Chip.Builder(this, launchClickable, deviceParams)
                    .setPrimaryLabelContent(ctaText)
                    .setChipColors(ChipColors(argb(ctaBg), argb(COLOR_WHITE)))
                    .setWidth(dp(120f))
                    .build(),
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(
                TimelineBuilders.Timeline.Builder()
                    .addTimelineEntry(
                        TimelineBuilders.TimelineEntry.Builder()
                            .setLayout(
                                LayoutElementBuilders.Layout.Builder()
                                    .setRoot(layout)
                                    .build(),
                            )
                            .build(),
                    )
                    .build(),
            )
            .build()

        return immediateFuture(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> = immediateFuture(
        ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .build(),
    )

    private fun <T> immediateFuture(value: T): ListenableFuture<T> = object : ListenableFuture<T> {
        override fun addListener(listener: Runnable, executor: Executor) = executor.execute(listener)
        override fun cancel(mayInterruptIfRunning: Boolean) = false
        override fun isCancelled() = false
        override fun isDone() = true
        override fun get(): T = value
        override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit): T = value
    }

    companion object {
        private const val RESOURCES_VERSION = "1"
        private const val COLOR_CRIMSON = 0xFFE53935.toInt()
        private const val COLOR_BLUE = 0xFF3B82F6.toInt()
        private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
        @Suppress("unused")
        private val TILE_COLORS = Colors(COLOR_BLUE, COLOR_WHITE, 0xFF000000.toInt(), COLOR_WHITE)
    }
}

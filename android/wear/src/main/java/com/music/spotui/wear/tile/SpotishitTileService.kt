/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.wear.tile

import androidx.concurrent.futures.ResolvableFuture
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.music.spotui.wear.NowState
import com.music.spotui.wear.PhoneLink
import com.music.spotui.wear.R
import com.music.spotui.wear.SpotishitTile
import com.music.spotui.wear.WearActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The Spotishit tile: the song playing on the phone and a button that starts song recognition.
 * Tapping the song opens the watch app.
 */
class SpotishitTileService : TileService() {

    private val scope = MainScope()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val answer = ResolvableFuture.create<TileBuilders.Tile>()
        scope.launch {
            val now = PhoneLink.firstState(this@SpotishitTileService)
            SpotishitTile.shows(now)
            answer.set(tile(requestParams.deviceConfiguration, now))
        }
        return answer
    }

    private fun tile(device: DeviceParameters, now: NowState): TileBuilders.Tile = TileBuilders.Tile.Builder()
        .setResourcesVersion(RESOURCES_VERSION)
        .setFreshnessIntervalMillis(0L)
        .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout(device, now.title, now.artist, now.playing)))
        .build()

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val resources = ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION).build()
        return ResolvableFuture.create<ResourceBuilders.Resources>().apply { set(resources) }
    }

    private fun layout(device: DeviceParameters, title: String, artist: String, playing: Boolean): LayoutElementBuilders.LayoutElement {
        val open = ModifiersBuilders.Clickable.Builder()
            .setId("open")
            .setOnClick(launch(null))
            .build()
        val recognize = ModifiersBuilders.Clickable.Builder()
            .setId("recognize")
            .setOnClick(launch(WearActivity.ROUTE_RECOGNIZE))
            .build()
        val song = LayoutElementBuilders.Column.Builder()
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build())
            .addContent(
                Text.Builder(this, title.ifEmpty { getString(R.string.nothing_playing) })
                    .setTypography(Typography.TYPOGRAPHY_TITLE3)
                    .setColor(argb(TEXT))
                    .setMaxLines(2)
                    .build(),
            )
            .addContent(
                Text.Builder(this, if (artist.isEmpty()) getString(R.string.open_app) else artist)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(TEXT_DIM))
                    .setMaxLines(1)
                    .build(),
            )
            .build()
        return PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(
                Text.Builder(this, if (playing) "Spotishit · ${getString(R.string.playing).lowercase()}" else "Spotishit")
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(ACCENT))
                    .build(),
            )
            .setContent(song)
            .setPrimaryChipContent(
                CompactChip.Builder(this, getString(R.string.whats_this_song), recognize, device)
                    .setChipColors(ChipColors(ACCENT, ON_ACCENT))
                    .build(),
            )
            .build()
    }

    private fun launch(route: String?): ActionBuilders.Action {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(WearActivity::class.java.name)
        if (route != null) {
            activity.addKeyToExtraMapping(WearActivity.EXTRA_ROUTE, ActionBuilders.AndroidStringExtra.Builder().setValue(route).build())
        }
        return ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build()
    }

    private companion object {
        const val RESOURCES_VERSION = "1"
        const val ACCENT = 0xFFBBA5FF.toInt()
        const val ON_ACCENT = 0xFF10101C.toInt()
        const val TEXT = 0xFFF2EEFF.toInt()
        const val TEXT_DIM = 0xFFB2ACCC.toInt()
    }
}

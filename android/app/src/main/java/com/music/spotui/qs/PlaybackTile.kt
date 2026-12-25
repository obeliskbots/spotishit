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

package com.music.spotui.qs

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** What the Quick Settings tile shows: its label, second line, on or off state, icon and spoken description. */
data class TileLook(
    val label: String,
    val subtitle: String,
    val active: Boolean,
    /** True for the play glyph (a tap starts playback), false for the pause glyph. */
    val playIcon: Boolean,
    val description: String,
)

/**
 * The Spotishit Quick Settings tile: how it looks for a playback state, and the Settings row that
 * offers to add it.
 */
object PlaybackTile {
    private const val TAG = "SpotishitTile"
    private const val PREFS = "spotishit_qs_tile"
    private const val KEY_ADDED = "added"

    /**
     * The tile's look for the state the widgets record. [running] is false when PlaybackService is
     * not running in this process, in which case a recorded playing flag is stale and is ignored.
     * [t] translates a user-visible string.
     */
    fun look(
        title: String,
        artist: String,
        playing: Boolean,
        preparing: Boolean,
        running: Boolean,
        t: (String) -> String,
    ): TileLook {
        val name = title.trim()
        val by = artist.trim()
        if (name.isEmpty()) {
            return TileLook(
                label = "Spotishit",
                subtitle = t("Tap to play"),
                active = false,
                playIcon = true,
                description = t("Play music"),
            )
        }
        val loading = running && preparing
        val on = running && (playing || preparing)
        val subtitle = when {
            loading -> t("Loading…")
            by.isNotEmpty() -> by
            on -> t("Playing")
            else -> t("Paused")
        }
        val description = (if (on) t("Pause {}") else t("Play {}")).replace("{}", name)
        return TileLook(label = name, subtitle = subtitle, active = on, playIcon = !on, description = description)
    }

    /** Records whether the tile is placed in Quick Settings. Called by [PlaybackTileService]. */
    internal fun setAdded(context: Context, added: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ADDED, added).apply()
    }

    /** True when the system reported that the tile was added and not removed since. */
    @JvmStatic
    fun isAdded(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ADDED, false)

    /** The detail line of the Settings row. */
    @JvmStatic
    fun summary(context: Context): String =
        if (isAdded(context)) Lang.t("In Quick Settings. Tap it to play or pause")
        else Lang.t("Play or pause from the notification shade")

    /**
     * Asks the system to add the tile. Android 13 and later show their own confirmation; earlier
     * versions have no such request, so a notice explains how to add the tile by hand.
     */
    @JvmStatic
    fun requestAdd(context: Context, done: Runnable?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            AppNotice.show(
                context,
                Lang.t("Edit Quick Settings to add it"),
                AppNoticeKind.INFO,
                6_000L,
            )
            return
        }
        val manager = context.getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            AppNotice.show(context, Lang.t("Not available on this phone"), AppNoticeKind.WARNING)
            return
        }
        try {
            manager.requestAddTileService(
                ComponentName(context, PlaybackTileService::class.java),
                "Spotishit",
                Icon.createWithResource(context, R.drawable.wgt_ic_play),
                ContextCompat.getMainExecutor(context),
            ) { result ->
                Log.i(TAG, "add request result=$result")
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED,
                    -> setAdded(context, true)
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> AppNotice.show(
                        context,
                        Lang.t("Edit Quick Settings to add it"),
                        AppNoticeKind.INFO,
                        6_000L,
                    )
                }
                done?.run()
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "add request failed: ${error.javaClass.simpleName}")
            AppNotice.show(
                context,
                Lang.t("Edit Quick Settings to add it"),
                AppNoticeKind.INFO,
                6_000L,
            )
        }
    }
}

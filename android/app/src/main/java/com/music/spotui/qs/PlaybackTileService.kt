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

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.ui.widget.WidgetCommands
import com.music.spotui.ui.widget.WidgetControl
import com.music.spotui.ui.widget.WidgetState

/**
 * The Spotishit tile in Quick Settings. It shows the current song and plays or pauses it.
 *
 * The tile reads the playback state that PlaybackService records for the home screen widgets and
 * sends the same play or pause command a widget sends. While the service runs, the command is
 * handled in this process at once and the shade stays open. When it is not running, the tile
 * opens [WidgetControl], which starts the service and resumes the last session; the shade closes
 * because Android starts the activity that way.
 */
class PlaybackTileService : TileService() {
    private var watched: SharedPreferences? = null
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    override fun onTileAdded() {
        super.onTileAdded()
        PlaybackTile.setAdded(this, true)
        refresh()
    }

    override fun onTileRemoved() {
        PlaybackTile.setAdded(this, false)
        super.onTileRemoved()
    }

    override fun onStartListening() {
        super.onStartListening()
        // The system only binds a tile it shows, so this also records a tile added before the app
        // could see onTileAdded, for example one restored with the device's settings.
        PlaybackTile.setAdded(this, true)
        val prefs = WidgetState.prefs(this)
        prefs.registerOnSharedPreferenceChangeListener(changed)
        watched = prefs
        refresh()
    }

    override fun onStopListening() {
        watched?.unregisterOnSharedPreferenceChangeListener(changed)
        watched = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val args = WidgetCommands.args(WidgetCommands.TOGGLE)
        if (WidgetCommands.runInProcess(args)) return
        if (isLocked) unlockAndRun { startPlayback(args) } else startPlayback(args)
    }

    /** Starts PlaybackService through [WidgetControl] and resumes the last session. */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startPlayback(args: Bundle) {
        val intent = Intent(this, WidgetControl::class.java)
            .setAction("com.music.spotui.qs.TOGGLE")
            .putExtras(args)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    REQUEST_TOGGLE,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (error: RuntimeException) {
            // The media session connection starts the service on its own when the activity cannot
            // be opened; playback may then wait until the app is next in the foreground.
            Log.w(TAG, "could not open the playback starter: ${error.javaClass.simpleName}")
            WidgetCommands.viaSession(applicationContext, args)
        }
    }

    /** Draws the tile from the recorded playback state. */
    private fun refresh() {
        val tile = qsTile ?: return
        val prefs = WidgetState.prefs(this)
        val look = PlaybackTile.look(
            title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty(),
            artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty(),
            playing = prefs.getBoolean(WidgetState.KEY_PLAYING, false),
            preparing = prefs.getBoolean(WidgetState.KEY_PREPARING, false),
            running = WidgetCommands.handler != null,
            t = Lang::t,
        )
        tile.label = look.label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = look.subtitle
        tile.state = if (look.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, if (look.playIcon) R.drawable.wgt_ic_play else R.drawable.wgt_ic_pause)
        tile.contentDescription = look.description
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = Lang.t(if (look.active) "Playing" else "Paused")
        }
        tile.updateTile()
    }

    private companion object {
        const val TAG = "SpotishitTile"
        const val REQUEST_TOGGLE = 0x5170
    }
}

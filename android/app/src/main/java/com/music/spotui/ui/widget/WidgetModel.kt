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

package com.music.spotui.ui.widget

import android.content.Context
import android.os.SystemClock
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.dj.DjWidgetBridge
import java.io.File

/** Everything the widgets draw, read once per redraw. */
internal class WidgetModel(
    val hasTrack: Boolean,
    val title: String,
    val artist: String,
    val artFile: File?,
    val playing: Boolean,
    val preparing: Boolean,
    val hasPrevious: Boolean,
    val liked: Boolean,
    val savable: Boolean,
    val shuffle: Boolean,
    val repeat: String,
    val trackId: String,
    val next: List<WidgetShortcut>,
    val position: Long,
    val duration: Long,
    val djActive: Boolean,
    val djTalking: Boolean,
    val djCaption: String,
    val signedIn: Boolean,
    val sources: ColorSources,
    val jump: List<WidgetShortcut>,
    val picks: WidgetSection?,
    val hour: Int,
) {
    companion object {
        fun load(app: Context): WidgetModel {
            val prefs = WidgetState.prefs(app)
            val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
            val artPath = prefs.getString(WidgetState.KEY_ART_FILE, "").orEmpty()
            val alive = WidgetPlayback.serviceAlive
            val now = WidgetPlayback.live
            val playing = alive && (now?.playing ?: prefs.getBoolean(WidgetState.KEY_PLAYING, false))
            val duration = if (alive) WidgetPlayback.durationMs else prefs.getLong(WidgetState.KEY_DURATION, 0L)
            var position = if (alive) WidgetPlayback.positionMs else prefs.getLong(WidgetState.KEY_POSITION, 0L)
            if (playing && WidgetPlayback.positionAt > 0L) position += SystemClock.elapsedRealtime() - WidgetPlayback.positionAt
            if (duration > 0L) position = position.coerceIn(0L, duration)
            return WidgetModel(
                hasTrack = title.isNotBlank(),
                title = title,
                artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty(),
                artFile = artPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile },
                playing = playing,
                preparing = alive && prefs.getBoolean(WidgetState.KEY_PREPARING, false),
                hasPrevious = prefs.getBoolean(WidgetState.KEY_PREVIOUS, false),
                liked = prefs.getBoolean(WidgetState.KEY_LIKED, false),
                savable = prefs.getBoolean(WidgetState.KEY_SAVABLE, true),
                shuffle = prefs.getBoolean(WidgetState.KEY_SHUFFLE, false),
                repeat = prefs.getString(WidgetState.KEY_REPEAT, "OFF").orEmpty(),
                trackId = prefs.getString(WidgetState.KEY_TRACK_ID, "").orEmpty(),
                next = WidgetState.next(app),
                position = position,
                duration = duration,
                djActive = alive && (now?.djActive ?: runCatching { DjWidgetBridge.active() }.getOrDefault(false)),
                djTalking = alive && now?.djTalking == true,
                djCaption = now?.caption.orEmpty(),
                signedIn = runCatching { SpotifySession.spDc(app).isNotBlank() }.getOrDefault(true),
                sources = WidgetColorSources.read(app, prefs),
                jump = WidgetFeed.jump(app),
                picks = WidgetFeed.picks(app),
                hour = WidgetFeed.hour(),
            )
        }
    }
}

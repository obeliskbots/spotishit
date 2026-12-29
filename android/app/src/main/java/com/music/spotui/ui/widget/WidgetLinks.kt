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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.music.spotui.MainActivity

/**
 * Names of the intent extras and destination kinds that connect a widget tap to a screen of
 * the app. A tap starts MainActivity with [EXTRA_KIND] set; the app opens the matching route.
 */
internal object WidgetLinks {
    /** Extra holding the destination kind: one of the KIND_ constants. */
    const val EXTRA_KIND = "widget_kind"

    /** Extra holding the Spotify id of the destination, when it has one. */
    const val EXTRA_ID = "widget_id"

    /** Extra holding the display name of the destination. */
    const val EXTRA_NAME = "widget_name"

    /** Extra holding the artist name of an album destination. */
    const val EXTRA_ARTIST = "widget_artist"

    /** Opens the app on its current screen. */
    const val KIND_HOME = "home"

    /** Opens the Now Playing screen. */
    const val KIND_PLAYER = "player"

    /** Opens the Liked Songs page. */
    const val KIND_LIKED = "liked"

    /** Opens a playlist page. */
    const val KIND_PLAYLIST = "playlist"

    /** Opens an album page. */
    const val KIND_ALBUM = "album"

    /** Opens an artist page. */
    const val KIND_ARTIST = "artist"

    /** A single song. Song suggestions are played, not opened. */
    const val KIND_TRACK = "track"

    /** Opens Search. */
    const val KIND_SEARCH = "search"

    /** Opens Settings > Appearance > Widgets. */
    const val KIND_WIDGET_SETTINGS = "widget_settings"

    /**
     * A tap intent that starts MainActivity with the destination in its extras. Each destination gets
     * its own action, so the launcher keeps one pending intent per tile.
     */
    fun open(
        context: Context,
        kind: String,
        id: String = "",
        name: String = "",
        artist: String = "",
    ): PendingIntent {
        // An album can come without an id, so the artist tells two albums with one name apart.
        val action = "com.music.spotui.widget.OPEN:$kind:$id:$name:$artist"
        val intent = Intent(context, MainActivity::class.java)
            .setAction(action)
            .putExtra(EXTRA_KIND, kind)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_NAME, name)
            .putExtra(EXTRA_ARTIST, artist)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

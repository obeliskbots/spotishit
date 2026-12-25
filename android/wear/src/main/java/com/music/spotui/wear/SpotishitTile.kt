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
package com.music.spotui.wear

import android.content.Context
import androidx.wear.tiles.TileService
import com.music.spotui.wear.tile.SpotishitTileService

/** Asks the system to redraw the Spotishit tile when something it shows has changed. */
object SpotishitTile {
    /** What the tile shows, or was asked to show last; null while this process does not know it. */
    @Volatile private var shown: Triple<String, String, Boolean>? = null

    /** Remembers [now] as what the tile shows; returns whether that is a change. */
    fun shows(now: NowState): Boolean {
        val look = Triple(now.title, now.artist, now.playing)
        return (look != shown).also { shown = look }
    }

    fun changed(context: Context) {
        if (shows(PhoneLink.now.value)) runCatching { TileService.getUpdater(context.applicationContext).requestUpdate(SpotishitTileService::class.java) }
    }
}

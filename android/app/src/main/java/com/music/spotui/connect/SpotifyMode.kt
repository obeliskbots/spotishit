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
package com.music.spotui.connect

import android.content.Context
import com.music.spotui.data.api.SpotifySession

/**
 * Reports whether Connect may run: the Spotify mode is on (`AppModes`, the single
 * source of truth for modes) and a Spotify session exists on this device.
 */
object SpotifyMode {
    @JvmStatic
    fun enabled(context: Context): Boolean {
        val app = context.applicationContext
        return com.music.spotui.modes.AppModes.spotifyEnabled(app) &&
            SpotifySession.spDc(app).isNotBlank()
    }
}

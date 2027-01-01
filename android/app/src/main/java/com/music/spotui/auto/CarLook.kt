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

package com.music.spotui.auto

import android.content.Context
import com.music.spotui.vibes.Design

/**
 * The look of the app's own pages in a car: OG Spotify, whose black and green suit the car's media
 * screen and which hangs up nothing for the holidays. Settings in a car have no page to choose
 * another.
 */
internal object CarLook {
    private const val PREFS = "spotishit_car"
    private const val WORN = "look"
    private const val NAME = "OG Spotify"

    /** Puts the look on the app, once for each install. */
    fun wear(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(WORN, null) == NAME) return
        Design.ALL.first { it.name == NAME }.apply(context)
        prefs.edit().putString(WORN, NAME).apply()
    }
}

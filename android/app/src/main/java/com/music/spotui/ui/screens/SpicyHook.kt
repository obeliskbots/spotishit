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

package com.music.spotui.ui.screens

import android.content.Context
import android.view.View
import com.music.spotui.lyrics.SpicyLyrics

/**
 * The two functions `AndroidView` needs for the Spicy lyrics view: [create] builds a lyrics view,
 * [bind] points an existing one at the current track. The lyrics view runs the given action when
 * the listener closes or expands it.
 */
object SpicyHook {
    fun create(
        inline: Boolean,
        title: String,
        artist: String,
        album: String,
        action: () -> Unit,
    ): (Context) -> View = { context -> SpicyLyrics.build(context, inline, action, title, artist, album) }

    fun bind(
        title: String,
        artist: String,
        album: String,
        action: () -> Unit,
    ): (View) -> Unit = { view -> SpicyLyrics.bind(view, title, artist, album, action) }
}

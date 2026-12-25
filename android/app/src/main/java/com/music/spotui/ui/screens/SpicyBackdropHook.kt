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

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.lyrics.SpicyBackdrop
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.ui.components.WhenCovered

/** The decorative background behind the player. */
object SpicyBackdropHook {
    /** Draws the background view of [SpicyLyrics.background] filling its parent. For [alone] see [SpicyBackdrop.alone]. */
    @Composable
    fun render(alone: Boolean) {
        var covered by remember { mutableStateOf(false) }
        WhenCovered(Unit) { covered = it }
        AndroidView(
            factory = SpicyLyrics::background,
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                (view as? SpicyBackdrop)?.run {
                    alone(alone)
                    covered(covered)
                }
            },
        )
    }
}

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.lyrics.SpicyLyrics

/**
 * Full-size decorative background behind the player. The view is produced by
 * [SpicyLyrics.background]; the update hook does nothing.
 *
 * [render] draws it; the class itself is the two `Function1` halves of
 * `AndroidView` (factory in mode 0, update in mode 1).
 */
class SpicyBackdropHook(
    private val mode: Int,
) : (Any?) -> Any? {

    override fun invoke(target: Any?): Any? {
        if (mode == MODE_CREATE) {
            return SpicyLyrics.background(target as Context)
        }
        return Unit
    }

    companion object {
        /** Builds the background view from a [Context]. */
        const val MODE_CREATE = 0

        /** No-op update. */
        const val MODE_UPDATE = 1

        /** Draws the background view filling its parent. */
        @Composable
        fun render() {
            AndroidView(
                factory = SpicyBackdropHook(MODE_CREATE) as (Context) -> View,
                modifier = Modifier.fillMaxSize(),
                update = SpicyBackdropHook(MODE_UPDATE) as (View) -> Unit,
            )
        }
    }
}

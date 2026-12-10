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

package com.music.spotui.play

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf

/**
 * The shuffle mode ("off", "shuffle" or "smart_shuffle") as Compose state, so screens redraw when
 * [LocalShuffle] changes it. The shuffle flag on the player state only tells on from off, so a
 * change between plain and smart shuffle would otherwise not be seen.
 */
object ShuffleModeState {
    private val current by lazy { mutableStateOf(LocalShuffle.wire()) }

    /** The current mode, read inside composition to follow changes. */
    val wire: State<String> get() = current

    /** Called by [LocalShuffle] after the mode changes. */
    @JvmStatic
    fun publish(value: String) {
        if (current.value != value) current.value = value
    }
}

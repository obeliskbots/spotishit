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

package com.music.spotui.audio

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** A paused player is looked at each second until nothing changes any more, and then rarely. */
class PausedPlayerTest {
    private val second = PausedPlayer.STEP_MS
    private val steady = PausedPlayer.STEADY_LOOKS

    @Test
    fun aPlayerThatStaysTheSameRestsUntilItChanges() {
        val paused = Any()
        assertEquals(List(steady) { second }, List(steady) { look(paused) })
        assertEquals(List(3) { PausedPlayer.REST_MS }, List(3) { look(paused) })
        assertEquals("after a change", second, look(Any()))
    }

    @Test
    fun aPlayerWithWorkToDoKeepsItsOwnTime() {
        val state = Any()
        repeat(steady + 1) { look(state) }
        assertEquals("playing", 1_000L, look(state, playing = true))
        assertEquals("loading", 1_000L, look(state, loading = true))
        assertEquals("waiting for data", 10L, look(state, usual = 10L, playbackState = Player.STATE_BUFFERING))
        assertEquals("a part of it asked for less", 200L, look(state, usual = 200L))
    }

    private fun look(
        state: Any,
        usual: Long = second,
        playbackState: Int = Player.STATE_READY,
        playing: Boolean = false,
        loading: Boolean = false,
    ) = PausedPlayer.untilNextLook(usual, state, playbackState, playing, loading)
}

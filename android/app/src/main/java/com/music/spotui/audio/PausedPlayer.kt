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
import java.lang.ref.WeakReference

/**
 * How often Media3 looks at a player whose song is paused.
 *
 * Its playback thread looks once a second for as long as the song is loaded, so a song that was
 * paused in the evening woke the processor all night whenever the phone was awake. Once the
 * song is loaded and the decoder has its first data, nothing changes any more: Play, a seek and
 * another song each cause a look of their own. The build has Media3 ask [untilNextLook] before it
 * plans its next look (`LibraryHooksClassVisitor` in `build-logic`).
 */
object PausedPlayer {
    /** Media3's own time between two looks. */
    internal const val STEP_MS = 1_000L

    /** The time between two looks at a player that did not change during [STEADY_LOOKS]. */
    internal const val REST_MS = 60_000L

    /** Looks in a row that found the same state before the player rests. */
    internal const val STEADY_LOOKS = 10

    private class Looks {
        var state = WeakReference<Any>(null)
        var same = 0
    }

    /** Each player has a playback thread, and this is only called on it. */
    private val looks = ThreadLocal.withInitial { Looks() }

    /**
     * The time in milliseconds until the next look, for which Media3 itself would wait [usual].
     * [state] is its `PlaybackInfo`, which is replaced by a new object whenever anything in it
     * changes, apart from the position and the length of the buffer. While the song is [loading]
     * each look brings the length of the buffer up to date, so the player does not rest.
     */
    @JvmStatic
    fun untilNextLook(usual: Long, state: Any, playbackState: Int, playing: Boolean, loading: Boolean): Long {
        if (playing || loading || playbackState != Player.STATE_READY || usual < STEP_MS) return usual
        val seen = checkNotNull(looks.get())
        if (seen.state.get() !== state) {
            seen.state = WeakReference(state)
            seen.same = 0
        }
        if (seen.same >= STEADY_LOOKS) return REST_MS
        seen.same++
        return usual
    }
}

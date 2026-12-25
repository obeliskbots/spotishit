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

package com.music.spotui.ui.tv

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.SongPlayer

/**
 * What the playback keys of a remote do, on every page of the TV. Next, Previous and Stop reach the
 * player through its media session.
 */
internal object TvMediaKeys {
    private const val STEP_MS = 10_000L

    /** Grows with every press. Now Playing shows its controls then, so the viewer sees what the key did. */
    var presses by mutableIntStateOf(0)
        private set

    /**
     * Acts on the press [event] and returns whether it was one of these keys. A key that is held
     * down repeats: it goes on seeking, but pauses or resumes only once.
     */
    fun press(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (event.repeatCount == 0) {
                if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play()
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (event.repeatCount == 0) SongPlayer.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (event.repeatCount == 0) SongPlayer.pause()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(STEP_MS)
            KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-STEP_MS)
            else -> return false
        }
        presses++
        return true
    }

    private fun seek(stepMs: Long) {
        SongPlayer.seekTo(target(SongPlayer.getCurrentPosition(), SongPlayer.getDuration(), stepMs))
    }

    /** The place [stepMs] away from [positionMs] in a song of [durationMs], which is 0 while the length is not known. */
    fun target(positionMs: Long, durationMs: Long, stepMs: Long): Long =
        (positionMs + stepMs).coerceIn(0L, if (durationMs > 0L) durationMs else Long.MAX_VALUE)
}

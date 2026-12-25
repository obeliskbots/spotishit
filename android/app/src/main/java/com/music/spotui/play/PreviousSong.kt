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

import android.content.Context
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.PodcastExtras

/**
 * What the Previous button does, as in Spotify: a song that has played for three seconds starts
 * again, before that the song before it plays. The first song of a list starts again as well,
 * unless Repeat list leads to the end of the list. The playback service (notification, headset,
 * widgets, other devices) and the players' buttons share these rules; a swipe always goes to the
 * song before.
 *
 * Episodes and book chapters keep their place: Previous goes to the row before them, or back by
 * the chosen skip when there is none.
 */
object PreviousSong {
    private const val RESTART_AFTER_MS = 3_000L

    /** Whether Previous starts the current song again although a song may come before it. Main thread. */
    fun restarts(): Boolean = !spoken() && restarts(SongPlayer.getCurrentPosition(), SongPlayer.getDuration())

    /** A live station has no length and no beginning to go back to. */
    internal fun restarts(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0L && positionMs > RESTART_AFTER_MS

    /** Previous without a song before: the current one starts again, and stays paused when it was. Main thread. */
    fun startAgain(context: Context) {
        if (spoken()) PodcastExtras.skip(context, forward = false) else SongPlayer.seekTo(0L)
    }

    private fun spoken(): Boolean =
        PodcastExtras.episodePlaying() || FreeAudiobooks.isChapter(SongPlayer.currentRequest)
}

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

package com.music.spotui.ui.notification

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.ProtectedOwnership

/**
 * Pauses the web player when it is heard although the app presents something else: another song, a
 * song that failed to start, or playback that the native player owns. Main thread.
 */
internal class StrayWebAudio(private val state: CurrentSongState) {
    private companion object {
        const val TAG = "PlaybackService"

        /** How long web player audio may differ from the presented song before it is paused. */
        const val STRAY_WEB_AUDIO_GRACE_MS = 3000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var check: Runnable? = null

    /**
     * Pauses web player audio that the app does not present. The check runs after a grace period so
     * handoffs, adopted successors and shuffle transitions settle first, and only acts if the
     * mismatch is still present then.
     */
    fun scheduleCheck() {
        if (check != null || reason() == null) return
        val next = Runnable {
            check = null
            val reason = reason() ?: return@Runnable
            Log.w(
                TAG,
                "pausing web player audio the app is not presenting reason=" + reason +
                    " page=" + SpotifyWebPlayer.currentItemKind + ":" + SpotifyWebPlayer.currentItemId +
                    " shownSongId=" + state.songId.value,
            )
            SpotifyWebPlayer.pause()
        }
        check = next
        handler.postDelayed(next, STRAY_WEB_AUDIO_GRACE_MS)
    }

    /** Drops a check that has not run yet. */
    fun cancel() {
        check?.let { handler.removeCallbacks(it) }
        check = null
    }

    /**
     * Returns why the web player's audio is not what the app presents, or null when it is. The web
     * player must not be audible while native playback owns the session, after it gave up ownership,
     * while the app holds a track that failed to start, or while it plays a different song than the
     * one shown in the app.
     */
    private fun reason(): String? {
        if (!SpotifyWebPlayer.isAudible) return null
        if (ProtectedOwnership.nativeOwns()) return "native-owns"
        if (!SpotifyWebPlayer.ownsPlayback) return "not-owned"
        if (SongPlayer.holdingFailedTrack) return "failed-track"
        if (SpotifyWebPlayer.currentItemKind != "track") return null
        val pageId = SpotifyWebPlayer.currentItemId
        val shown = state.queue.value.firstOrNull { it.id == state.songId.value } ?: return null
        if (pageId.isBlank() || shown.spotifyTrackId.isBlank() || shown.spotifyTrackId == pageId) return null
        // Relinked tracks carry another id for the same recording, so the title must differ too.
        val pageTitle = SpotifyWebPlayer.pageMediaTitle
        if (pageTitle.isBlank() || sameSongTitle(pageTitle, shown.title)) return null
        return "different-song"
    }

    private fun sameSongTitle(a: String, b: String): Boolean {
        fun norm(value: String) = value.lowercase().substringBefore(" (").substringBefore(" - ").filter { it.isLetterOrDigit() }
        val x = norm(a)
        val y = norm(b)
        return x.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
    }
}

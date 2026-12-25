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

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.play.ShuffleModeState
import com.music.spotui.ui.components.LoadingDelay
import com.music.spotui.ui.components.PlaybackProgressClock
import com.music.spotui.ui.components.visibleStep
import com.music.spotui.ui.viewmodel.PlayerViewModel

// What Now Playing shows of the playback beside the song itself, and how it follows the engine.

/** How often the position is worked out while a song plays, and the engine is asked while it loads. */
private const val TICK_MS = 300L

/** How often the engine is asked while a song plays steadily. */
private const val RESYNC_MS = 3_000L

// Both values are floored at zero. An unknown duration can be reported as a negative
// number, and such a value is kept out of the time labels and the seek bar.
internal fun activePositionMs(): Long =
    (if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.positionMs else SongPlayer.getCurrentPosition())
        .coerceAtLeast(0L)

private fun activeDurationMs(): Long =
    (if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.durationMs else SongPlayer.getDuration())
        .coerceAtLeast(0L)

/** How far one song is and where its sound comes from. Each song has its own, which begins with what the engine says. */
internal class SongProgress {
    val position = mutableLongStateOf(activePositionMs())
    val duration = mutableLongStateOf(activeDurationMs())
    var source by mutableStateOf(SongPlayer.currentSource)
    var quality by mutableStateOf(SongPlayer.currentQuality)

    /** The song has been loading for long enough to show it. */
    val loadingLong = mutableStateOf(false)
}

/** What the engine is doing, for the parts of Now Playing that show it. [FollowPlayback] keeps it up to date. */
internal class PlayerPlayback(private val player: PlayerViewModel) {
    val clock = PlaybackProgressClock()
    var spotifyPreparing by mutableStateOf(SongPlayer.isPreparingSpotifyPlayback())
    var spotifyStarted by mutableStateOf(SpotifyWebPlayer.hasStartedRequestedRoutePlayback)
    var loading by mutableStateOf(SongPlayer.isBufferingOrLoading())
    var rebuffering by mutableStateOf(SongPlayer.isRebuffering())
    var shuffleMode by mutableStateOf(SpotifyWebPlayer.displayedSpotifyShuffleMode)
    private var requestSeen by mutableStateOf(SongPlayer.currentRequest)

    /** The song is being prepared or waits for its data. */
    val starting: Boolean
        get() = loading || player.currentSongPreparingState.value || (spotifyPreparing && !spotifyStarted)

    /** The address that plays. A composable that reads it runs again when the engine turns out to have moved to another one. */
    val request: String
        get() = SongPlayer.currentRequest.also { requestSeen }

    /** Takes over what the engine says, for the song of [progress]. */
    fun sync(progress: SongProgress, playing: Boolean, now: Long = SystemClock.uptimeMillis()) {
        val position = activePositionMs()
        val duration = activeDurationMs()
        val rate = runCatching { SongPlayer.getPlaybackSpeed() }.getOrDefault(1f)
        clock.sync(position, duration, rate, playing, now)
        progress.position.longValue = position
        progress.duration.longValue = duration
        progress.source = SongPlayer.currentSource
        progress.quality = SongPlayer.currentQuality
        spotifyPreparing = SongPlayer.isPreparingSpotifyPlayback()
        spotifyStarted = SpotifyWebPlayer.hasStartedRequestedRoutePlayback
        syncLoading()
        shuffleMode = SpotifyWebPlayer.displayedSpotifyShuffleMode
        requestSeen = SongPlayer.currentRequest
    }

    fun syncLoading() {
        loading = SongPlayer.isBufferingOrLoading()
        rebuffering = SongPlayer.isRebuffering()
    }

    /** Moves the song of [progress] to [fraction] of its length. */
    fun seek(progress: SongProgress, fraction: Float) {
        val target = clock.commitSeek(fraction)
        progress.position.longValue = target
        SongPlayer.seekTo(target)
    }
}

/** Keeps [playback] and the [progress] of the song [songId] as the engine has them while Now Playing is open. */
@Composable
internal fun FollowPlayback(player: PlayerViewModel, songId: Int, playback: PlayerPlayback, progress: SongProgress) {
    val playing = player.currentSongPlayingState.value
    val preparing = player.currentSongPreparingState.value
    val playingNow by rememberUpdatedState(playing)
    val progressNow by rememberUpdatedState(progress)
    // The ticker below stops while playback is paused, so a shuffle change made then (from
    // the menu, the notification or another device) is taken from the shuffle mode state.
    val shuffleWire = ShuffleModeState.wire.value
    LaunchedEffect(shuffleWire) { playback.shuffleMode = SpotifyWebPlayer.displayedSpotifyShuffleMode }
    LaunchedEffect(playback) {
        SongPlayer.positionMs.collect { playback.sync(progressNow, playingNow) }
    }
    // Playback ticker: refreshes progress, duration, and playback state immediately on track or
    // playback-state changes, extrapolates position locally every 300 ms while playing steadily,
    // and resyncs authoritative engine state every 3 s (or every 300 ms while preparing/buffering).
    LaunchedEffect(songId, playing, preparing) {
        playback.sync(progress, playingNow)
        while (true) {
            val loading = playback.starting || playback.rebuffering
            if (!playing && !loading) break
            visibleStep(TICK_MS)
            val now = SystemClock.uptimeMillis()
            if (loading || playback.clock.needsDriftResync(now, RESYNC_MS)) {
                playback.sync(progress, playingNow, now)
            } else {
                progress.position.longValue = playback.clock.positionAt(now)
            }
        }
    }
    LaunchedEffect(preparing, songId) {
        if (!preparing) playback.syncLoading()
    }
    LoadingDelay(playback.starting, progress.loadingLong)
}

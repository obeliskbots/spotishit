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

package com.music.spotui.ui

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.BackgroundMemory
import com.music.spotui.lyrics.ForegroundTrim
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.PlaybackStart
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Gives memory back to the system once a screen has settled, and again once each later song has begun on it.
 *
 * Start-up, and leaving a screen such as the previews, the player or the lyrics, frees much native
 * memory (artwork, video and parsing buffers) that the allocator keeps until it is asked for it,
 * and leaves compiled code in memory that the next screen does not use.
 * [BackgroundMemory.releaseWhileShown] returns both. It runs on a background-priority thread, at
 * most every [REPEAT_MS], and only when all of these hold, checked on the main thread immediately
 * before each of its two steps:
 *
 * - the back-stack entry that started the wait has been resumed for [SETTLE_MS] without a break,
 *   and is still resumed;
 * - the app is in front with the screen on;
 * - nothing touched the app window for [QUIET_INPUT_MS];
 * - playback is not in a time-limited step (a track start, a crossfade, rebuffering while it
 *   should play, next-track preparation or a Direct preparation).
 *
 * A step that finds one of these conditions unmet waits for another settle interval. A step that
 * has started cannot be interrupted; a touch during it is not detected. The hidden app's memory
 * is handled by `BackgroundMemory`.
 *
 * No Java heap collection is requested here. Measured on a Pixel 7a, a forced collection after
 * start-up brought the drop in resident memory forward by a few seconds, but by 45 to 90 seconds
 * after launch the runtime's own collections had reached the same level with or without it.
 *
 * For measurements, creating the file `idle-collect-off` in the app's external files directory
 * (`Android/data/<package>/files/`) switches the release off for processes started afterwards.
 */
object IdleCollect {
    /** How long a back-stack entry must stay resumed before memory is released. */
    private const val SETTLE_MS = 12_000L

    /** How long the app window must have gone without a touch. */
    private const val QUIET_INPUT_MS = 5_000L

    /** Least time between two releases. */
    private const val REPEAT_MS = 60_000L

    /** Name of the measurement switch file in the external files directory. */
    private const val OFF_SWITCH = "idle-collect-off"

    private const val TAG = "SpicyMemory"

    /** When the last release finished, in elapsed real time; 0 before the first. Main thread. */
    private var releasedAt = 0L

    private var switchedOff: Boolean? = null

    /**
     * Releases memory once each time [entry] has been resumed for [SETTLE_MS], and again after
     * each change of the playing [song], which is read from Compose state: the start of a song
     * brings much code back that is not used afterwards. The wait is cancelled when the entry
     * stops being resumed. Called on the main thread.
     */
    suspend fun afterSettle(context: Context, entry: LifecycleOwner, song: () -> Int) {
        if (switchedOff(context)) return
        entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                do {
                    delay(maxOf(SETTLE_MS, untilNextRelease()))
                } while (blockedReason() != null || !release(entry))
                val played = song()
                snapshotFlow(song).first { it != played }
            }
        }
    }

    private fun untilNextRelease(): Long =
        if (releasedAt == 0L) 0L else releasedAt + REPEAT_MS - SystemClock.elapsedRealtime()

    private fun switchedOff(context: Context): Boolean = switchedOff
        ?: runCatching { File(context.getExternalFilesDir(null), OFF_SWITCH).exists() }.getOrDefault(false)
            .also { off ->
                switchedOff = off
                if (off) Log.i(TAG, "Memory release on settled screens is off ($OFF_SWITCH present)")
            }

    /** Returns why nothing may be released now, or null when it may. Main thread only. */
    private fun blockedReason(): String? {
        if (!SpicyPerformance.analyze()) return "app not in front"
        val sinceInput = SystemClock.uptimeMillis() - ForegroundTrim.lastInteractionAt()
        if (sinceInput < QUIET_INPUT_MS) return "recent input"
        return playbackBusy()
    }

    /**
     * The same time-limited playback steps that hold back background memory work
     * (`BackgroundMemory.playbackBusy`), read here because that check is package-private.
     */
    private fun playbackBusy(): String? = runCatching {
        val songs = SongPlayer
        if (songs.isCrossfadeActive()) return@runCatching "crossfade"
        if (songs.awaitingStart) return@runCatching "track starting"
        val player = songs.exoPlayer
        if (player != null && player.playWhenReady &&
            player.playbackState == androidx.media3.common.Player.STATE_BUFFERING
        ) return@runCatching "buffering"
        if (CrossfadeStart.busy()) return@runCatching "next track preparing"
        if (PlaybackStart.isDirectPreparing()) return@runCatching "Direct preparing"
        null
    }.getOrNull()

    /** Releases memory on a background-priority thread; false when a step has to wait. */
    private suspend fun release(entry: LifecycleOwner): Boolean {
        val finished = CompletableDeferred<Boolean>()
        thread(name = "Spotishit-idle-release", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            finished.complete(
                BackgroundMemory.releaseWhileShown {
                    entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && blockedReason() == null
                },
            )
        }
        return finished.await().also { done -> if (done) releasedAt = SystemClock.elapsedRealtime() }
    }
}

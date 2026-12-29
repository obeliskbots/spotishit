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

package com.music.spotui.ui.widget

import android.os.Looper
import android.os.SystemClock
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjWidgetBridge
import kotlin.math.abs

/**
 * What the player does now, as the widgets show it: whether it plays, the song, and a steady
 * estimate of the position in it.
 */
internal object WidgetPlayback {
    /** How far back [smoothPosition] looks, how far it may run ahead of a reading, and the drop that restarts it. */
    private const val CLOCK_WINDOW_MS = 2_000L
    private const val CLOCK_STEP_MS = 350L
    private const val CLOCK_JUMP_MS = 400L

    /**
     * True while PlaybackService is alive in this process. A force-stop kills the process without
     * running onDestroy, so a stored "playing" flag is shown only when this flag is set.
     */
    @Volatile
    var serviceAlive = false

    /** Playback position as last read on the main thread, and when it was read. */
    @Volatile
    var positionMs = 0L
        private set

    @Volatile
    var durationMs = 0L
        private set

    @Volatile
    var positionAt = 0L
        private set

    /** [positionAt] in [SystemClock.uptimeMillis] time, which the main thread's handler uses. */
    var positionUptime = 0L
        private set

    /** The position the player last reported, before [smoothPosition]; for the timing trace. */
    var reportedMs = 0L
        private set

    /**
     * The playback state as the app shows it, read on the main thread: whether it plays (the app's
     * own play state, or the AI DJ talking), the song, and the DJ's state and words.
     */
    class Live(val playing: Boolean, val songId: Int, val djActive: Boolean, val djTalking: Boolean, val caption: String) {
        val signature: String get() = "$playing|$songId|$djActive|$djTalking|$caption"
    }

    @Volatile
    var live: Live? = null
        private set

    /**
     * Reads the playback position and the live state ([Live]). Main thread only, because the
     * player and the app's playback state live there.
     */
    fun capture() {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        if (!serviceAlive) {
            live = null
            return
        }
        runCatching {
            val state = SongPlayer.currentState()
            val now = SystemClock.uptimeMillis()
            val reported = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
            val playing = state?.playingState?.value == true
            reportedMs = reported
            positionMs = smoothPosition(reported, now, playing, state?.songId?.value ?: 0, SongPlayer.getPlaybackSpeed())
            durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
            positionAt = SystemClock.elapsedRealtime()
            positionUptime = now
        }
        runCatching {
            val state = SongPlayer.currentState() ?: return@runCatching
            val talking = DjWidgetBridge.talking()
            live = Live(
                playing = state.playingState.value || talking,
                songId = state.songId.value,
                djActive = DjWidgetBridge.active(),
                djTalking = talking,
                caption = if (talking) DjWidgetBridge.caption() else "",
            )
        }
    }

    /** Recent readings for [smoothPosition]: when each was read and its position minus speed × time. */
    private val clockSamples = ArrayDeque<Pair<Long, Double>>()

    private var clockSong = Int.MIN_VALUE
    private var clockSpeed = 1f

    /**
     * The playback position at [now] ([SystemClock.uptimeMillis]) from the player's [reported]
     * position. With hardware offload the S25 reports the position in steps of about 240 ms, so a
     * reading can be up to one step old, which made lyric lines land early or late by different
     * amounts. A reading is never ahead of the true position at the moment it is read, so the
     * largest of (reading - speed x time read) over the last two seconds, carried forward to [now],
     * is the closest estimate. It is kept within [CLOCK_STEP_MS] of the reading, and a reading
     * well behind it (a seek back or a stall), a new song, a new speed or a pause starts over.
     */
    private fun smoothPosition(reported: Long, now: Long, playing: Boolean, songId: Int, speed: Float): Long {
        if (!playing || songId != clockSong || abs(speed - clockSpeed) > 0.001f) {
            clockSamples.clear()
            clockSong = songId
            clockSpeed = speed
            if (!playing) return reported
        }
        val offset = reported - speed.toDouble() * now
        while (clockSamples.size > 1 && now - clockSamples.first().first > CLOCK_WINDOW_MS) clockSamples.removeFirst()
        val best = clockSamples.maxOfOrNull { it.second }
        if (best != null && offset < best - CLOCK_JUMP_MS) clockSamples.clear()
        clockSamples.addLast(now to offset)
        val estimate = (clockSamples.maxOf { it.second } + speed.toDouble() * now).toLong()
        return estimate.coerceIn(reported, reported + CLOCK_STEP_MS)
    }
}

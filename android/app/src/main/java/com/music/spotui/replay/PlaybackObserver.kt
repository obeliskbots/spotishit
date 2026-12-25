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
package com.music.spotui.replay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.replay.compat.toReplaySong
import com.music.spotui.replay.stats.ListeningRecorder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Samples the player every few seconds while audio plays and reports what is playing.
 *
 * Listening statistics ([ListeningRecorder]) and scrobbling both need the same facts: which
 * track is audible, for how long, and when playback stops. Reading them from one sampler on
 * the main thread keeps the two in agreement and avoids hooks inside the playback engine.
 * The sampler slows down while a start is pending and stops once nothing plays and nothing is
 * asked to play. The playback service calls [poke] whenever the shared playing state changes,
 * which starts it again.
 */
object PlaybackObserver {

    /** Receives one call per sample while audio plays, and one when it stops. */
    interface Listener {
        /** [song] is audible at [positionMs] of [durationMs] (0 when not yet known). */
        fun onSample(song: SongsModel, positionMs: Long, durationMs: Long)

        /** Playback paused, stopped or ended. */
        fun onStopped()
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val listeners = CopyOnWriteArrayList<Listener>()
    private var started = false
    private var wasPlaying = false
    private var lastTickAt = 0L

    /** True while a tick is planned; main thread only. */
    private var ticking = false

    /** Whether audio is audible now; what another Spotify device plays is not. Replaced in tests. */
    internal var audible: () -> Boolean = {
        !com.music.spotui.connect.RemoteFollow.live && runCatching { SongPlayer.isPlaying() }.getOrDefault(false)
    }

    /**
     * Whether the player is asked to play, which includes a start that is still buffering.
     * Replaced in tests.
     */
    internal var askedToPlay: () -> Boolean = {
        !com.music.spotui.connect.RemoteFollow.live &&
            runCatching { SongPlayer.currentState()?.playingState?.value == true }.getOrDefault(false)
    }

    /** Whether audio plays or is asked to play, so that the position moves or is about to. Main thread. */
    internal fun playingOrAsked(): Boolean = audible() || askedToPlay()

    /** Starts sampling. Safe to call more than once. */
    fun start(context: Context) {
        if (started) return
        ListeningRecorder.init(context)
        begin()
    }

    /** Marks the sampler started and plans the first tick, without the recorder; for tests too. */
    internal fun begin() {
        started = true
        ticking = true
        main.post(tick)
    }

    /** True while a tick is planned. For tests. */
    internal val isTicking: Boolean get() = ticking

    /** Returns the sampler to its initial state. For tests. */
    internal fun resetForTest() {
        main.removeCallbacks(tick)
        started = false
        ticking = false
        wasPlaying = false
        lastTickAt = 0L
        listeners.clear()
    }

    fun addListener(listener: Listener) {
        if (listener !in listeners) listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /** The queue entry that is selected in the player, or null when none is. */
    fun currentSong(): SongsModel? {
        val state = SongPlayer.currentState() ?: return null
        val queue = state.queue.value
        val id = state.songId.value
        return queue.firstOrNull { it.id == id } ?: queue.getOrNull(state.songIndex.value)
    }

    /** Up to [count] queue entries that follow the selected one. */
    fun songsAhead(count: Int): List<SongsModel> {
        val state = SongPlayer.currentState() ?: return emptyList()
        return state.queue.value.asSequence().drop(state.songIndex.value + 1).take(count).toList()
    }

    private val tick = object : Runnable {
        override fun run() {
            lastTickAt = SystemClock.elapsedRealtime()
            val playing = audible()
            if (playing) {
                val song = currentSong()
                if (song != null) sample(song)
            } else if (wasPlaying) {
                stopped()
            }
            wasPlaying = playing
            // While nothing plays and nothing is asked to play, the next change of the playing
            // state calls poke, so no tick is planned.
            ticking = playing || askedToPlay()
            if (ticking) main.postDelayed(this, if (playing) PLAYING_INTERVAL_MS else IDLE_INTERVAL_MS)
        }
    }

    private fun sample(song: SongsModel) {
        val position = runCatching { SongPlayer.getCurrentPosition() }.getOrDefault(0L)
        val duration = runCatching { SongPlayer.getDuration() }.getOrDefault(0L)
            .takeIf { it > 0 } ?: song.durationMs.toLong()
        song.toReplaySong()?.let { replaySong ->
            runCatching { ListeningRecorder.onSample(replaySong, position, duration) }
                .onFailure { Log.w(TAG, "Could not record a listening sample", it) }
        }
        listeners.forEach { listener ->
            runCatching { listener.onSample(song, position, duration) }
                .onFailure { Log.w(TAG, "Listener failed on a sample", it) }
        }
    }

    private fun stopped() {
        runCatching { ListeningRecorder.onStopped() }
        listeners.forEach { listener -> runCatching { listener.onStopped() } }
    }

    /**
     * Asks for a sample now, for example right after the user starts or pauses playback. Starts
     * the sampler again when it had stopped. Safe to call from any thread.
     */
    fun poke() {
        main.post {
            if (!started) return@post
            if (ticking && SystemClock.elapsedRealtime() - lastTickAt < MIN_POKE_GAP_MS) return@post
            ticking = true
            main.removeCallbacks(tick)
            main.post(tick)
        }
    }

    private const val TAG = "PlaybackObserver"

    /** Under [com.music.spotui.replay.stats.ListeningRecorder]'s 8 second step cap. */
    private const val PLAYING_INTERVAL_MS = 5_000L
    private const val IDLE_INTERVAL_MS = 10_000L
    private const val MIN_POKE_GAP_MS = 1_000L
}

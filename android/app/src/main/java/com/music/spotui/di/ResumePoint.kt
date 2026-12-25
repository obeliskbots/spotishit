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

package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.replay.PlaybackObserver

/**
 * Keeps the resume position of the playing track stored, so that a cold start continues where
 * the listener stopped, whether it is opened from the app, a widget, the notification or a
 * media button (all of them restore the session through `SongPlayer.setRestorePoint`).
 *
 * The position is saved when playback pauses or stops, when the app is hidden, when the playback
 * service is destroyed, and at most every [PLAYING_INTERVAL_MS] while a track plays. The periodic
 * saves ride on the samples [PlaybackObserver] already takes while audio plays, so they add no
 * timer of their own and nothing runs while playback is paused. Each save is handed to the
 * session writer thread ([CurrentSongState.persistPosition]), which stores it only while the
 * stored session still names the same track.
 */
object ResumePoint {
    /** Least time between two periodic saves of the same track. */
    const val PLAYING_INTERVAL_MS = 10_000L

    /**
     * A position this close to the end of the track is stored as the start of the track, so a
     * song that played to its end does not resume on its last second.
     */
    const val END_MARGIN_MS = 3_000L

    /** Time after a seek before its position is saved, so the player has applied it. */
    const val SEEK_SETTLE_MS = 750L

    private const val TAG = "ResumePoint"

    /** Most retries of a seek save that could not read a settled position yet. */
    private const val SEEK_RETRIES = 4

    private val throttle = ResumeThrottle(PLAYING_INTERVAL_MS)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var attached = false

    // The request of the latest seek whose position is not stored yet, and the retries left for
    // it. After the retries the seek stays pending without a timer until the player becomes
    // ready ([playerReady]), a newer seek replaces it, another request is loaded, or the player
    // is released ([forgetSeek]). Main thread only.
    private var seekQuery: String? = null
    private var seekRetries = 0
    private val seekSave = Runnable { saveSeek() }

    private val listener = object : PlaybackObserver.Listener {
        override fun onSample(song: SongsModel, positionMs: Long, durationMs: Long) {
            save(force = false)
        }

        override fun onStopped() {
            save(force = true)
        }
    }

    /** Starts the periodic saves. Called once at start-up, after [PlaybackObserver.start]. */
    @JvmStatic
    fun attach() {
        if (attached) return
        attached = true
        PlaybackObserver.addListener(listener)
    }

    /** Saves the current position now, for a pause, the app being hidden or the service stopping. */
    @JvmStatic
    fun saveNow() {
        if (Looper.myLooper() == Looper.getMainLooper()) save(force = true)
        else main.post { save(force = true) }
    }

    /**
     * Saves the position shortly after a seek, so a seek made while playback is paused is kept
     * for a cold start. Repeated seeks within [SEEK_SETTLE_MS] lead to one save.
     */
    @JvmStatic
    fun noteSeek() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            seekQuery = SongPlayer.resumePoint()?.first ?: SongPlayer.currentRequest.takeIf { it.isNotBlank() }
            seekRetries = SEEK_RETRIES
            main.removeCallbacks(seekSave)
            main.postDelayed(seekSave, SEEK_SETTLE_MS)
        } else {
            main.post { noteSeek() }
        }
    }

    /**
     * Stores [positionMs] as the resume position of [query] right away. Used for a seek that
     * moved the restore point of a song no player has loaded yet (a restored song before its
     * first play): no player position can be read for it later. A seek to the start is stored as
     * a confirmed start, so it replaces the stored position. Main thread.
     */
    @JvmStatic
    fun saveUnloadedSeek(query: String, positionMs: Long) {
        forgetSeek()
        val state = SongPlayer.currentState() ?: return
        val position = storedPosition(positionMs, 0L, confirmedStart = positionMs <= 0L)
        if (throttle.shouldSave(query, position, SystemClock.elapsedRealtime(), force = true)) {
            Log.i(TAG, "Resume position saved at $position ms before the song was loaded")
            state.persistPosition(query, position)
        }
    }

    /**
     * Called on the main thread when the local player becomes ready. A seek whose position could
     * not be read yet (the player was still buffering, or a Direct seek was still pending) is
     * saved now when the player still holds the same request. When the position is still not
     * settled (a Direct seek can be marked pending for a moment after the player reports ready),
     * the seek gets a new, bounded series of retries.
     */
    @JvmStatic
    fun playerReady() {
        if (seekQuery == null) return
        main.removeCallbacks(seekSave)
        seekRetries = SEEK_RETRIES
        saveSeek()
    }

    /** Drops a seek that waits to be saved, because the player is being released. Main thread. */
    @JvmStatic
    fun forgetSeek() {
        main.removeCallbacks(seekSave)
        seekQuery = null
        seekRetries = 0
    }

    /**
     * Saves the position of the latest seek. When the position is not settled yet, it is tried
     * again after [SEEK_SETTLE_MS], at most [SEEK_RETRIES] times, and then stays pending for
     * [playerReady] (a seek to the start while paused can buffer for longer than the retries
     * last). A seek for a request that is no longer loaded is dropped.
     */
    private fun saveSeek() {
        val query = seekQuery ?: return
        val loaded = SongPlayer.resumePoint()?.first
        if (loaded != null && loaded != query) {
            seekQuery = null
            return
        }
        if (save(force = true)) {
            seekQuery = null
            PodcastProgress.saveNow()
            return
        }
        if (seekRetries-- > 0) main.postDelayed(seekSave, SEEK_SETTLE_MS)
    }

    /**
     * Saves the current position. Returns true when the position was settled (a position after
     * the start, or a confirmed start), whether or not it differed from the last stored one.
     */
    private fun save(force: Boolean): Boolean {
        return runCatching {
            val point = SongPlayer.resumePoint()
            if (point == null) {
                if (force) Log.i(TAG, "Resume position not saved: ${SongPlayer.resumePointMissReason()}")
                return false
            }
            val state = SongPlayer.currentState() ?: return false
            val duration = runCatching { SongPlayer.getDuration() }.getOrDefault(0L)
            // A position of 0 is stored only when the player is loaded and ready, so a track that
            // is still preparing never overwrites the restored position.
            val confirmedStart = point.second <= 0L && SongPlayer.isLoadedAndReady()
            val position = storedPosition(point.second, duration, confirmedStart)
            if (throttle.shouldSave(point.first, position, SystemClock.elapsedRealtime(), force)) {
                if (force) Log.i(TAG, "Resume position saved at $position ms")
                state.persistPosition(point.first, position)
            }
            position > 0L
        }.onFailure { Log.w(TAG, "Resume position save failed", it) }.getOrDefault(false)
    }

    /**
     * The position to store for [positionMs] of a track of [durationMs] (0 when unknown): the
     * start of the track (1 ms, because a stored 0 means "no position") when a position after the
     * start is within [END_MARGIN_MS] of the end or when [confirmedStart] says a loaded, ready
     * player is at 0, otherwise the position itself. An unconfirmed 0 stays 0, so it is not
     * stored, even for a track shorter than [END_MARGIN_MS].
     */
    internal fun storedPosition(positionMs: Long, durationMs: Long, confirmedStart: Boolean = false): Long =
        when {
            confirmedStart && positionMs <= 0L -> 1L
            positionMs > 0L && durationMs > 0L && positionMs >= durationMs - END_MARGIN_MS -> 1L
            else -> positionMs
        }
}

/**
 * Decides which resume positions are written. A forced save (pause, hide, service stop) is
 * written whenever the position changed; a periodic save of the same track at most once per
 * [intervalMs]; the first position of a new track at once. Positions of 0 or less are never
 * written, because the stored session already starts each new track at 0.
 */
internal class ResumeThrottle(private val intervalMs: Long) {
    private var query: String? = null
    private var positionMs = -1L
    private var savedAtMs = 0L

    @Synchronized
    fun shouldSave(query: String, positionMs: Long, nowMs: Long, force: Boolean): Boolean {
        if (query.isBlank() || positionMs <= 0L) return false
        val sameTrack = query == this.query
        if (sameTrack && positionMs == this.positionMs) return false
        if (!force && sameTrack && nowMs - savedAtMs < intervalMs) return false
        this.query = query
        this.positionMs = positionMs
        savedAtMs = nowMs
        return true
    }
}

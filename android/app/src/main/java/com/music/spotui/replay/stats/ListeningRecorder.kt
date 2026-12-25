/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/data/stats/ListeningRecorder.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.stats

import android.content.Context
import com.music.spotui.replay.PlaybackObserver
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.compat.durationMillis

/**
 * Turns the player's ticking into the numbers [ListeningStats] keeps.
 *
 * ## Why it samples rather than measures
 *
 * Reading the track's position when it ends and calling that the listening is wrong in every
 * direction: a track skipped at 0:20 reports twenty seconds it did play, a track seeked back over
 * reports less than it played, a track left paused for an hour reports the same as one played
 * through, and a track the process is stopped under reports nothing at all.
 *
 * So this is fed from [com.music.spotui.replay.PlaybackObserver], which only ticks while audio is
 * actually coming out, and each tick contributes the wall-clock time since the last one. Seeking
 * cannot inflate it because the position is not used for minutes. Pausing cannot inflate it
 * because no tick happens. The gap either side of a pause is capped at [MAX_STEP_MS], which stops
 * an hour on the lock screen from arriving as an hour of listening on the first tick after resume.
 *
 * The cost is that the few seconds before the first tick of each track are not counted: an
 * undercount of at most one sample interval per track, which is preferred to any overcount.
 *
 * ## Minutes and plays are different questions
 *
 * Minutes accumulate continuously. A play is counted once per listen, when enough of the track
 * has gone by to call it listened to, by [PlayRule]. The position is used for one thing only: a
 * track that jumps back to its start after it was listened to (repeat one, or a replay from the
 * start) begins a new listen, so it can count as a second play.
 */
object ListeningRecorder {

    private var currentId: String? = null
    private var lastSampleAt: Long = 0L
    private var lastPositionMs: Long = 0L
    private var playedThisTrack: Long = 0L
    private var playCounted = false
    private var samplesSinceFlush = 0

    /** True after playback stopped: the next tick sets the clock and contributes nothing. */
    private var needsAnchor = true

    /**
     * One tick of the player's sampler: [song] is audible at [positionMs].
     *
     * [durationMs] is the decoder's figure when it has one; the row's stated runtime stands in
     * until it does, and a track with neither has to clear [PlayRule.FLOOR_MS] to count as a play.
     */
    @Synchronized
    fun onSample(song: Song, positionMs: Long, durationMs: Long) {
        val now = System.currentTimeMillis()
        if (song.videoId != currentId) {
            // A new track anchors the clock and contributes nothing yet; see the class note on
            // undercounting.
            currentId = song.videoId
            lastSampleAt = now
            lastPositionMs = positionMs
            playedThisTrack = 0L
            playCounted = false
            needsAnchor = false
            return
        }
        if (needsAnchor) {
            // The same track resumed after a pause: the listen continues, unless it was started
            // again from the beginning.
            if (restarted(positionMs)) {
                playedThisTrack = 0L
                playCounted = false
            }
            lastSampleAt = now
            lastPositionMs = positionMs
            needsAnchor = false
            return
        }
        val step = (now - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = now
        if (restarted(positionMs)) {
            playedThisTrack = 0L
            playCounted = false
        }
        lastPositionMs = positionMs
        if (step <= 0L) return
        playedThisTrack += step

        val length = durationMs.takeIf { it > 0 } ?: song.durationMillis()
        val counts = !playCounted && PlayRule.counts(playedThisTrack, length)
        if (counts) playCounted = true

        ListeningStats.record(enriched(song), step, counts)

        if (++samplesSinceFlush >= FLUSH_EVERY || counts) {
            samplesSinceFlush = 0
            ListeningStats.flush()
        }
    }

    /**
     * Whether the track went back to its start after it had been listened to, which begins a new
     * listen. A seek back within the track, or a jump back before thirty seconds were heard, does
     * not.
     */
    private fun restarted(positionMs: Long): Boolean =
        positionMs + RESTART_JUMP_MS < lastPositionMs &&
            positionMs < RESTART_WINDOW_MS &&
            (playCounted || playedThisTrack >= PlayRule.FLOOR_MS)

    /**
     * Playback stopped, paused, or moved on.
     *
     * The next tick anchors the clock rather than contributing: without that, a player paused for
     * an afternoon would hand [MAX_STEP_MS] of listening to whatever was on screen when it
     * resumed. The track and how much of it was heard are kept, so a pause and resume is one
     * listen and one play, as the play history import counts it.
     */
    @Synchronized
    fun onStopped() {
        needsAnchor = true
        samplesSinceFlush = 0
        ListeningStats.flush()
    }

    // ── Filling in what the queue didn't carry ──────────────────────────────

    /**
     * [song] with the artist id, album id, album name and cover that the catalog lists for it, as
     * far as [TrackFacts] knows them.
     *
     * A queue entry carries the album name but not the album or artist ids, which the album chart
     * and the artist rows need. An unknown track is looked up together with the ones that play after
     * it, because a request for every song would keep the radio of the phone awake longer each time. The
     * song is returned unchanged meanwhile rather than holding the sample back. Files on the device
     * are never looked up, because the catalog does not know their ids.
     */
    private fun enriched(song: Song): Song {
        if (song.localUri != null || !TrackFacts.isTrackId(song.videoId)) return song
        val facts = TrackFacts.known(song.videoId)
        if (facts == null) {
            val ahead = PlaybackObserver.songsAhead(LOOKED_UP_AHEAD).map { it.spotifyTrackId }
            appContext?.let { TrackFacts.request(it, ahead + song.videoId) }
            return song
        }
        return song.copy(
            artistId = song.artistId ?: facts.artistId,
            albumId = song.albumId ?: facts.albumId,
            albumName = song.albumName ?: facts.albumName,
            thumbnailUrl = song.thumbnailUrl ?: facts.art,
            leadArtist = facts.artistName,
        )
    }

    /**
     * The most a single tick may contribute: a shade over the sampler's interval, so an ordinary
     * tick that arrived late is still counted in full, while the gap across a pause is not.
     */
    private const val MAX_STEP_MS = 8_000L

    /** How many of the songs that play next are looked up with an unknown one: about an hour of music. */
    private const val LOOKED_UP_AHEAD = 19

    /** A backward jump of more than this much, to [RESTART_WINDOW_MS] or earlier, is a restart. */
    private const val RESTART_JUMP_MS = 10_000L

    /** How near the start of the track a jump back must land to count as a restart. */
    private const val RESTART_WINDOW_MS = 15_000L

    /**
     * Twenty-four ticks, about two minutes of listening between disk writes. A play is written as
     * soon as it counts, pausing or stopping writes at once (see [onStopped]), and the Replay page
     * writes before it reads, so if the process ends only the listening minutes of the last two
     * minutes can be lost.
     */
    private const val FLUSH_EVERY = 24

    @Volatile
    private var appContext: Context? = null

    /** Gives the recorder the application context it needs for catalog requests. */
    fun init(context: Context) {
        appContext = context.applicationContext
    }
}

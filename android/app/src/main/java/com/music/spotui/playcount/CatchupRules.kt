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

package com.music.spotui.playcount

import kotlin.math.max
import kotlin.math.min

/**
 * The decisions of Spotify Catchup ([SpotifyCatchup]), kept free of Android so they can be unit
 * tested. Times are milliseconds; positions are positions in the track.
 *
 * The rules lean one way on purpose: when it is not certain whether Spotify already received a
 * play, the play counts as received. A play that is lost costs one history entry; a play sent
 * twice would add an entry the listener never made, which Catchup must never do.
 */
object CatchupRules {
    /** Spotify records a play once it has been heard for this long. */
    const val SPOTIFY_COUNT_MS = 30_000L

    /**
     * A play that reached Spotify for at least this long is treated as recorded. It is lower than
     * [SPOTIFY_COUNT_MS] so that a measurement that ran a little short, or a saved progress that
     * lags the real one by a few seconds, still counts as recorded and is never sent again.
     */
    const val SAFE_COUNTED_MS = 20_000L

    /**
     * A song that played on the page for this long at a stretch is not started there again during the
     * same listen: Spotify has recorded it, or is about to, and a second start would be a second play.
     */
    const val PAGE_COUNTED_MS = 28_000L

    /**
     * Time a listen may miss on the hidden page besides the page's own start-up time: the page
     * reports that it took the active slot a moment after it starts, and a resumed song needs a
     * moment to continue there.
     */
    const val LANDING_SLACK_MS = 8_000L

    /** Listens shorter than this are not kept; the page could not even start the song in that time. */
    const val MIN_LISTEN_MS = 10_000L

    /** A position change larger than the time that passed plus this is a seek, not playback. */
    const val SEEK_SLACK_MS = 2_500L

    /** The most separate parts kept for one listen; further seeks extend the last part. */
    const val MAX_SEGMENTS = 24

    /** The most waiting plays kept; the oldest are let go first. */
    const val MAX_PENDING = 2_000

    /** How many times a play is started on the page before it is given up as not playable there. */
    const val MAX_ATTEMPTS = 3

    /** A listen interrupted by the end of the process is continued when the song resumes within this time. */
    const val RESUME_WINDOW_MS = 30 * 60_000L

    /** The fastest a song can play. */
    private const val MAX_SPEED = 3

    /** Plays waiting longer than this are let go: Spotify would record them long after they happened. */
    const val MAX_AGE_MS = 60L * 24 * 60 * 60_000L

    /** What Catchup says while its plays wait for the night. */
    const val WAITS_FOR_BEDTIME = "Waiting for bedtime"

    /** One part of a listen: the track was heard from [startMs] to [endMs]. */
    data class Segment(val startMs: Long, val endMs: Long) {
        val lengthMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    }

    /** Total time heard over [segments]. */
    fun listenedMs(segments: List<Segment>): Long = segments.sumOf { it.lengthMs }

    /**
     * Adds one playback step to [segments]: the track moved from [fromMs] to [toMs] while
     * [elapsedMs] of real time passed at [speed]. Ordinary progress extends the last part; a jump
     * (a seek, or a restart from the beginning) starts a new part at [toMs] and adds nothing.
     * Returns the new list; the input is not changed.
     */
    fun advance(segments: List<Segment>, fromMs: Long, toMs: Long, elapsedMs: Long, speed: Float): List<Segment> {
        val expected = (elapsedMs.coerceAtLeast(0L) * max(speed, 0.25f)).toLong()
        val step = toMs - fromMs
        val playing = step >= -500L && step <= expected + SEEK_SLACK_MS
        if (segments.isEmpty()) return listOf(Segment(if (playing) fromMs else toMs, toMs.coerceAtLeast(if (playing) fromMs else toMs)))
        val last = segments.last()
        return if (playing && fromMs >= last.startMs && fromMs <= last.endMs + SEEK_SLACK_MS) {
            segments.dropLast(1) + Segment(last.startMs, max(last.endMs, toMs))
        } else if (segments.size >= MAX_SEGMENTS) {
            // Too many parts: the rest of the listen extends the last part by the time heard.
            val heard = if (playing) step.coerceAtLeast(0L) else 0L
            segments.dropLast(1) + Segment(last.startMs, last.endMs + heard)
        } else {
            segments + Segment(toMs, toMs)
        }
    }

    /** Parts that cover no time are left out; the rest keep their order. */
    fun cleaned(segments: List<Segment>): List<Segment> = segments.filter { it.lengthMs > 0L }

    /** What happens to a listen when it ends. */
    enum class Decision {
        /** Spotify did not receive it: it waits for Catchup. */
        QUEUE,
        /** The hidden page played it long enough; Spotify has it. */
        COUNTED,
        /** Too short to be worth sending. */
        TOO_SHORT,
        /** Counting was off by choice for this listen (setting, account, a source Spotify already counts). */
        EXCLUDED,
    }

    /**
     * Decides a finished listen: [listenedMs] heard in Spotishit, [pageMs] of it played on the
     * hidden page while that page was online, [startingMs] of it spent while the page was still
     * loading or starting the song (bounded by [PlayCountRules.START_ALLOWANCE_MS] per start), and
     * whether counting was [excluded] by choice at any point of the listen.
     *
     * A listen is queued only when the page played none of it, or when it missed a large part of a
     * listen long enough for Spotify to record a play. A listen shorter than [SPOTIFY_COUNT_MS] that
     * the page also played is not queued: Spotify records no play for either, and sending it again
     * could add a second history entry for one listen.
     */
    fun decide(listenedMs: Long, pageMs: Long, excluded: Boolean, startingMs: Long = 0L): Decision = when {
        excluded -> Decision.EXCLUDED
        pageMs >= SAFE_COUNTED_MS -> Decision.COUNTED
        listenedMs < MIN_LISTEN_MS -> Decision.TOO_SHORT
        pageMs > 0L && listenedMs < SPOTIFY_COUNT_MS -> Decision.COUNTED
        pageMs > 0L && pageMs + startingMs >= listenedMs - LANDING_SLACK_MS -> Decision.COUNTED
        else -> Decision.QUEUE
    }

    /** What happens to a play whose replay stopped before its end. */
    enum class Outcome {
        /** Spotify has (or may have) recorded it: it is finished and never sent again. */
        SENT,
        /** Nothing that Spotify records reached it: it may be sent again later, from the start. */
        RETRY,
        /** It could not be started on the page often enough: it is given up. */
        GIVE_UP,
    }

    /**
     * Decides a replay that stopped early: [targetMs] was to be played, [replayedMs] was heard on
     * the page, [landed] says whether the page ever played the song, [attempts] counts the starts
     * so far. A replay that reached [SAFE_COUNTED_MS], or most of a short listen, is finished:
     * starting it again could add a second play.
     */
    fun afterStop(targetMs: Long, replayedMs: Long, landed: Boolean, attempts: Int): Outcome = when {
        replayedMs >= SAFE_COUNTED_MS -> Outcome.SENT
        replayedMs >= targetMs - 1_500L && replayedMs > 0L -> Outcome.SENT
        // A short listen that was partly heard already gave Spotify the same short play.
        landed && replayedMs > 0L && targetMs < SPOTIFY_COUNT_MS -> Outcome.SENT
        attempts >= MAX_ATTEMPTS -> Outcome.GIVE_UP
        else -> Outcome.RETRY
    }

    /**
     * Whether a song that starts playing at [positionMs] continues a listen that was saved when the
     * process ended ([draftTrack], last heard at [draftPositionMs], saved at wall time [draftSavedAt]).
     * The same song resumed soon after, no further on than it can have played since, is the same listen.
     * After the clock was set back the time between is unknown and counts as none.
     */
    fun continues(
        draftTrack: String,
        draftPositionMs: Long,
        draftSavedAt: Long,
        track: String,
        positionMs: Long,
        now: Long,
    ): Boolean {
        val passed = (now - draftSavedAt).coerceAtLeast(0L)
        return draftTrack == track &&
            passed <= RESUME_WINDOW_MS &&
            positionMs >= draftPositionMs - 5_000L &&
            positionMs <= draftPositionMs + 20_000L + passed * MAX_SPEED
    }

    /** A key that names one listen: the account, the track and the second it started. */
    fun key(owner: String, trackId: String, startedAtMs: Long): String =
        owner.take(16) + ":" + trackId + ":" + (startedAtMs / 1_000L)

    /**
     * The replay plan for [segments]: parts in the order heard, each kept inside the track
     * ([durationMs], when known), overlapping neighbours joined. Its total is the time to replay.
     */
    fun plan(segments: List<Segment>, durationMs: Long): List<Segment> {
        val inside = segments.mapNotNull { part ->
            val end = if (durationMs > 0L) min(part.endMs, durationMs) else part.endMs
            val start = part.startMs.coerceAtLeast(0L)
            if (end - start >= 1_000L) Segment(start, end) else null
        }
        val joined = ArrayList<Segment>()
        for (part in inside) {
            val last = joined.lastOrNull()
            if (last != null && part.startMs >= last.startMs && part.startMs <= last.endMs + 1_000L) {
                joined[joined.size - 1] = Segment(last.startMs, max(last.endMs, part.endMs))
            } else {
                joined += part
            }
        }
        return joined
    }

    /**
     * Where a part that was heard until [endMs] stops on the page, whose song lasts [durationMs]
     * there (0 when not known). A song that was heard to its end stops a little before it: left
     * alone, the page's player would go on to a song that the listener never played.
     */
    fun stopAt(endMs: Long, durationMs: Long): Long {
        val stop = endMs - STEP_MS
        return if (durationMs > 0L) min(stop, durationMs - END_MS).coerceAtLeast(0L) else stop
    }

    /** See [stopAt]: about half the time between two looks at the page, and the time kept before a song's end. */
    private const val STEP_MS = 250L
    private const val END_MS = 1_500L

    /** The conditions Catchup checks before it plays anything; see [blocker]. */
    data class Conditions(
        val enabled: Boolean,
        val countingOn: Boolean,
        val signedIn: Boolean,
        val online: Boolean,
        val steady: Boolean,
        val metered: Boolean,
        val mobileAllowed: Boolean,
        val dataSaver: Boolean,
        /** Whether the listener lets plays be sent at night, which has not come yet. */
        val beforeBedtime: Boolean,
        val batterySaver: Boolean,
        val batteryLow: Boolean,
        val listening: Boolean,
        val otherDevicePlaying: Boolean,
        val backedOff: Boolean,
        val manual: Boolean,
        /** Whether the phone's WebView can play Spotify; asking loads the whole web engine. */
        val pageSupported: () -> Boolean,
    )

    /**
     * Why Catchup cannot play now, as a short line for the listener, or null when it can. A
     * manual start ("Catch up now") passes the Wi-Fi, bedtime and battery saver checks, never the others.
     */
    fun blocker(c: Conditions): String? = when {
        !c.enabled -> "Spotify Catchup is off"
        !c.countingOn -> "Count plays on Spotify is off"
        !c.signedIn -> "Sign in to Spotify to catch up"
        c.listening -> "Waiting while you listen"
        !c.online -> "Waiting for a connection"
        !c.steady -> "Waiting for a steadier connection"
        c.dataSaver -> "Waiting for Wi-Fi (Data saver is on)"
        c.metered && !c.mobileAllowed && !c.manual -> "Waiting for Wi-Fi"
        c.beforeBedtime && !c.manual -> WAITS_FOR_BEDTIME
        c.batterySaver && !c.manual -> "Waiting while battery saver is on"
        c.batteryLow -> "Waiting for more battery"
        c.otherDevicePlaying -> "Waiting while Spotify plays on another device"
        c.backedOff && !c.manual -> "Taking a short break"
        !c.pageSupported() -> "This phone's WebView can't play Spotify"
        else -> null
    }

    /**
     * How long to wait before looking again when the last [looks] looks in a row found the same
     * reason to wait. The end of playback, a new connection and the listener ask for a look of their
     * own, so while nothing changes the looks move from one to eight minutes apart.
     */
    fun waitMs(looks: Int): Long = 60_000L shl (looks - 3).coerceIn(0, 3)

    /** "1 play" or "N plays". */
    fun plays(count: Int): String = if (count == 1) "1 play" else "$count plays"
}

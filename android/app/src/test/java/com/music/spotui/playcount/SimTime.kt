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

import java.util.PriorityQueue
import kotlin.random.Random

/** The main thread of a simulated phone: work runs in the order of its time, and time jumps from one piece to the next. */
internal class SimTime : MainThread {
    private class Work(val at: Long, val order: Long, val run: Runnable)

    private val waiting = PriorityQueue(compareBy<Work>({ it.at }, { it.order }))
    private var order = 0L
    var now = 1_000_000L
        private set

    override fun elapsed(): Long = now

    /** How far the time of day was set forward, or back when negative. */
    var clockSetBy = 0L
    override fun clock(): Long = EPOCH + now + clockSetBy
    override fun postDelayed(task: Runnable, delayMs: Long) {
        waiting += Work(now + delayMs.coerceAtLeast(0L), order++, task)
    }
    override fun removeCallbacks(task: Runnable) {
        waiting.removeAll { it.run === task }
    }

    /** Runs [action] in [delayMs]. */
    fun after(delayMs: Long, action: () -> Unit) = postDelayed(Runnable { action() }, delayMs)

    /** Runs everything that is due within the next [ms]. */
    fun pass(ms: Long) {
        val end = now + ms
        while (waiting.isNotEmpty() && waiting.peek()!!.at <= end) {
            val next = waiting.poll()!!
            now = next.at
            next.run.run()
        }
        now = end
    }

    private companion object {
        const val EPOCH = 1_766_000_000_000L
    }
}

/** A song of the simulated catalogue. Spotify's recording and the one Spotishit plays can differ in length. */
internal class SimSong(val id: String, val pageMs: Long, val localMs: Long, val kind: Kind) {
    enum class Kind { TRACK, FILE, EPISODE }

    val uri: String get() = if (kind == Kind.EPISODE) "spotify:episode:$id" else "spotify:track:$id"
    val counts: Boolean get() = kind == Kind.TRACK
    override fun toString(): String = id.take(4)
}

/** One continuous play of a song: from its start until another song, or the same one from its beginning, takes its place. */
internal class SimPlay(val uri: String, val startedAt: Long, val catchup: String?) {
    /** The times in which it was heard, or played on the page. */
    val stretches = ArrayList<LongRange>()

    /** How much of the song was played, in song time. */
    var songMs = 0L

    /** Asked for in another Spotify app, which starts it for Spotify itself. */
    var picked = false

    /** When the song left the player, or null while it is still on it. */
    var endedAt: Long? = null

    /** False once something of the listener's choice kept the song from being counted. */
    var eligible = true

    fun name(): String = uri.substringAfterLast(':').take(4)
}

/** Writes down what one player plays. */
internal class SimLedger(private val time: SimTime) {
    val plays = ArrayList<SimPlay>()
    private var since = 0L
    private var rate = 0f

    val current: SimPlay? get() = plays.lastOrNull()?.takeIf { it.endedAt == null }

    /** A song starts, or the player holds none ([uri] null). */
    fun begin(uri: String?, catchup: String? = null) {
        sound(0f)
        current?.endedAt = time.now
        if (uri != null) plays += SimPlay(uri, time.now, catchup)
    }

    /** The song that just ended is taken up again: its play goes on. */
    fun reopen() {
        if (current == null) plays.lastOrNull()?.endedAt = null
    }

    /** From now on the current song plays at [newRate]; 0 while it stands still. */
    fun sound(newRate: Float) {
        val play = current
        if (play != null && rate > 0f && time.now > since) {
            play.songMs += ((time.now - since) * rate).toLong()
            val last = play.stretches.lastOrNull()
            if (last != null && last.last >= since - 1) play.stretches[play.stretches.size - 1] = last.first..time.now
            else play.stretches += since..time.now
        }
        since = time.now
        rate = if (play == null) 0f else newRate
    }
}

/** How well the simulated connection and Spotify's servers do. */
internal class SimWeather(
    /** How often a start is refused, is never answered, or takes seconds. */
    val refused: Double,
    val unanswered: Double,
    val slow: Double,
    /** How often a song gets an advertisement item before it. */
    val ads: Double,
    /** How often the page loads a song that never begins, and how often it stops for a moment. */
    val hangs: Double,
    val hiccups: Double,
    /** How often a report of the page is late, or carries an old answer on the active device. */
    var lateReports: Double,
    var staleActive: Double,
) {
    companion object {
        /** Nothing goes wrong, for sessions that follow a script. */
        fun clear() = SimWeather(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val CALM = SimWeather(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.02)
        val USUAL = SimWeather(0.03, 0.01, 0.05, 0.02, 0.003, 0.02, 0.01, 0.05)
        val ROUGH = SimWeather(0.15, 0.08, 0.2, 0.08, 0.02, 0.1, 0.1, 0.2)
    }
}

internal fun Random.chance(share: Double): Boolean = nextDouble() < share
internal fun Random.between(from: Long, to: Long): Long = if (to <= from) from else nextLong(from, to + 1)

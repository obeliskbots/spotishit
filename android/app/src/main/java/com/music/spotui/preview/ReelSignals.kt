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
package com.music.spotui.preview

import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh
import org.json.JSONObject

/**
 * What the listener did with one song of the Previews feed while it was on screen: how long its
 * clip played, how often it started over, and the explicit actions taken.
 */
data class ReelView(
    val item: ReelItem,
    /** Milliseconds of clip audio heard while the song was on screen. */
    val listenedMs: Long,
    /** Length of the clip, normally 30 seconds. */
    val clipMs: Long = 30_000L,
    /** How many times the clip played to its end and started again. */
    val loops: Int = 0,
    val liked: Boolean = false,
    val fullPlay: Boolean = false,
    val added: Boolean = false,
    val shared: Boolean = false,
    /** True when the listener said the song is not for them. */
    val rejected: Boolean = false,
    /** True when the clip never became available, so the view says nothing about taste. */
    val noClip: Boolean = false,
)

/**
 * Turns a [ReelView] into an engagement value from 0 to 1, the label the ranker learns from.
 *
 * Explicit actions decide on their own: a like, a full play, adding to a playlist or sharing
 * count close to 1, and "Not for me" counts 0. Otherwise the value follows how much of the clip
 * was heard, judged against the listener's own pace ([SkipPace]): a skip within about one and a
 * half seconds is a fast skip and counts almost nothing, a clip heard to its end counts well and
 * a clip that started over counts nearly as much as a like.
 */
object Engagement {
    /** Views at or above this value reset the doomscrolling counters. */
    const val POSITIVE = 0.62

    /** The engagement of [view] for a listener whose usual pace is [pace]. */
    fun reward(view: ReelView, pace: SkipPace): Double {
        if (view.rejected) return 0.0
        if (view.liked) return 1.0
        if (view.fullPlay) return 0.97
        if (view.added) return 0.95
        if (view.shared) return 0.9
        val heard = view.listenedMs
        if (pace.isFast(heard)) return 0.02
        val clip = view.clipMs.coerceAtLeast(5_000L)
        val fraction = min(1.0, heard.toDouble() / clip)
        var r = 0.12 + 0.5 * fraction
        // Judged against the listener's own pace: someone who usually moves on after 4 seconds
        // shows interest by staying for 12, someone who listens for 20 does not.
        val relative = heard.toDouble() / max(2_500.0, pace.typicalMs)
        r += 0.12 * tanh((relative - 1.0) * 0.8)
        if (view.loops >= 1) r = max(r, 0.8 + 0.05 * min(2, view.loops - 1))
        else if (fraction >= 0.95) r = max(r, 0.7)
        return r.coerceIn(0.03, 0.9)
    }

    /** True when [view] was a fast skip for a listener with [pace]. */
    fun fast(view: ReelView, pace: SkipPace): Boolean =
        !view.noClip && !view.liked && !view.fullPlay && !view.added && !view.shared && pace.isFast(view.listenedMs)
}

/**
 * The listener's usual time per song, as an exponentially weighted average of the time heard
 * before moving on. A fast skip is shorter than [FAST_MS] and also well below the usual time, so
 * a listener who habitually moves on quickly is not treated as bored on every song.
 */
class SkipPace(var typicalMs: Double = 9_000.0) {
    /** Updates the average with one view that lasted [heardMs]. */
    fun record(heardMs: Long) {
        val v = heardMs.coerceIn(0L, 60_000L).toDouble()
        typicalMs = typicalMs * 0.85 + v * 0.15
    }

    /** True when [heardMs] counts as a fast skip. */
    fun isFast(heardMs: Long): Boolean = heardMs < FAST_MS && heardMs < max(900.0, typicalMs * 0.6)

    companion object {
        /** The longest time that can count as a fast skip. */
        const val FAST_MS = 1_500L
    }
}

/** Why the feed moves to something different. */
enum class ExploreReason {
    /** Several fast skips in a row. */
    FAST_SKIPS,

    /** Many songs without a like or a long listen. */
    NO_LIKES,
}

/**
 * Notices when the listener scrolls without finding anything: several fast skips in a row, or
 * many songs without a like or a long listen while engagement stays low. The feed then moves to
 * a different genre. A pause of [cooldown] songs follows each move, so one move can show whether
 * it worked before the next one.
 */
class ReelBoredom(
    private val fastLimit: Int = 3,
    private val dryLimit: Int = 9,
    private val cooldown: Int = 6,
) {
    var fastStreak = 0
        private set
    var dryRun = 0
        private set
    private var sinceMove = cooldown
    private val recent = ArrayDeque<Double>()

    /** Records one view with engagement [reward]; returns a reason when the feed should move. */
    fun record(reward: Double, fast: Boolean, noClip: Boolean = false): ExploreReason? {
        if (noClip) return null
        sinceMove++
        recent.addLast(reward)
        while (recent.size > 8) recent.removeFirst()
        if (reward >= Engagement.POSITIVE) {
            fastStreak = 0
            dryRun = 0
            return null
        }
        fastStreak = if (fast) fastStreak + 1 else 0
        dryRun++
        if (sinceMove < cooldown) return null
        val reason = when {
            fastStreak >= fastLimit -> ExploreReason.FAST_SKIPS
            dryRun >= dryLimit && recent.average() < 0.3 -> ExploreReason.NO_LIKES
            else -> null
        }
        if (reason != null) moved()
        return reason
    }

    /** Resets the counters after the feed moved for another reason. */
    fun moved() {
        fastStreak = 0
        dryRun = 0
        sinceMove = 0
    }
}

/**
 * The listener's goals in the feed: find a number of songs they like, then the next number.
 * Each goal counts the likes made since it started. A streak counts the days in a row with at
 * least one like.
 */
class ReelGoals(
    var level: Int = 0,
    var progress: Int = 0,
    var total: Int = 0,
    var streakDays: Int = 0,
    var lastLikeDay: Long = -1L,
) {
    /** The number of likes the current goal asks for. */
    val target: Int get() = targetOf(level)

    /** Counts a like made on [day] (days since the epoch); returns true when it completed a goal. */
    fun like(day: Long): Boolean {
        total++
        when {
            lastLikeDay == day -> Unit
            lastLikeDay == day - 1 -> streakDays++
            else -> streakDays = 1
        }
        lastLikeDay = day
        progress++
        if (progress >= target) {
            level++
            progress = 0
            return true
        }
        return false
    }

    /** Takes back a like that was removed again while the same goal runs. */
    fun unlike() {
        total = max(0, total - 1)
        progress = max(0, progress - 1)
    }

    /** The goals as JSON. */
    fun toJson(): JSONObject = JSONObject().put("level", level).put("progress", progress).put("total", total)
        .put("streak", streakDays).put("lastDay", lastLikeDay)

    companion object {
        private val LADDER = intArrayOf(5, 8, 10, 12, 15)

        /** The likes the goal at [level] asks for. */
        fun targetOf(level: Int): Int = LADDER.getOrElse(level) { LADDER.last() }

        /** Goals written by [toJson]; a streak whose last like is older than yesterday is reset. */
        fun from(json: JSONObject?, today: Long): ReelGoals {
            if (json == null) return ReelGoals()
            val goals = ReelGoals(
                json.optInt("level"), json.optInt("progress"), json.optInt("total"),
                json.optInt("streak"), json.optLong("lastDay", -1L),
            )
            if (goals.lastLikeDay < today - 1) goals.streakDays = 0
            return goals
        }
    }
}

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
package com.music.spotui.bedtime

import android.content.Context
import com.music.spotui.BuildConfig
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.drive.Drive
import com.music.spotui.modes.AppModes
import com.music.spotui.playcount.PlayCountSettings
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The hours in which the listener sleeps, from the minute of the day [from] to the minute [to], and
 * what the app does then once the bedtime is [on]: it fills Google Drive with [playlists] that are
 * played often, and Spotify Catchup sends its plays ([catchup]) then instead of during the day.
 */
data class BedtimePlan(
    val on: Boolean = false,
    val from: Int = 23 * 60,
    val to: Int = 7 * 60,
    val playlists: Boolean = true,
    val catchup: Boolean = true,
) {
    /** How many minutes the night lasts. */
    val length: Int get() = Math.floorMod(to - from, DAY)

    /** Whether [now] lies in the night. */
    fun holds(now: LocalTime): Boolean = Math.floorMod(now.toSecondOfDay() - from * 60, DAY * 60) < length * 60

    /** The time from [now] until the next night begins, which is not the one that [now] lies in. */
    fun untilStart(now: LocalTime): Duration = until(from, now)

    /** The time from [now], which lies in the night, until its end. */
    fun untilEnd(now: LocalTime): Duration = until(to, now)

    private fun until(minute: Int, now: LocalTime): Duration {
        val left = Math.floorMod(minute * 60 - now.toSecondOfDay(), DAY * 60)
        return Duration.ofSeconds(if (left == 0) DAY * 60L else left.toLong())
    }

    /** The night with its begin moved to [minute]; its end gives way when the night would be too short. */
    fun startingAt(minute: Int): BedtimePlan {
        val moved = copy(from = Math.floorMod(minute, DAY))
        return if (moved.length >= SHORTEST) moved else moved.copy(to = Math.floorMod(moved.from + SHORTEST, DAY))
    }

    /** The night with its end moved to [minute]; its begin gives way when the night would be too short. */
    fun endingAt(minute: Int): BedtimePlan {
        val moved = copy(to = Math.floorMod(minute, DAY))
        return if (moved.length >= SHORTEST) moved else moved.copy(from = Math.floorMod(moved.to - SHORTEST, DAY))
    }

    companion object {
        /** The minutes of a day. */
        const val DAY = 24 * 60

        /** The fewest minutes a night can last. */
        const val SHORTEST = 60
    }
}

/** The bedtime the listener set (`spotishit_bedtime`). [BedtimeJobs] does the work of the night. */
object Bedtime {
    const val PREFS = "spotishit_bedtime"
    private const val ASKED = "asked"
    private const val DAY_MS = 24 * 60 * 60_000L

    private val plans = MutableStateFlow<BedtimePlan?>(null)

    fun state(context: Context): StateFlow<BedtimePlan?> {
        now(context)
        return plans.asStateFlow()
    }

    /** What the listener chose, or the usual hours while there is no bedtime yet. */
    @JvmStatic
    fun now(context: Context): BedtimePlan = plans.value ?: read(context).also { plans.value = it }

    /** Stores [plan] and plans the work of the next night. */
    fun set(context: Context, plan: BedtimePlan) {
        if (plan == now(context)) return
        plans.value = plan
        prefs(context).edit()
            .putBoolean("on", plan.on)
            .putInt("from", plan.from)
            .putInt("to", plan.to)
            .putBoolean("playlists", plan.playlists)
            .putBoolean("catchup", plan.catchup)
            .apply()
        BedtimeJobs.changed(context)
    }

    /**
     * Whether Spotify Catchup keeps its plays for the night, which has not come yet. The [oldest] of
     * them says when it was heard: a night can pass that sends none, for example without Wi-Fi, and
     * such plays are sent by day.
     */
    fun holdsPlaysBack(context: Context, oldest: Long): Boolean =
        now(context).run { on && catchup && !holds(LocalTime.now()) } && System.currentTimeMillis() - oldest in 0 until DAY_MS

    /** Whether Spotify Catchup has plays to send at all on this phone. */
    fun catchupOffered(context: Context): Boolean =
        AppModes.spotifyEnabled(context) && PlayCountSettings.enabled(context) && SpotifySession.spDc(context).isNotBlank()

    /** Whether a new install still has to be asked for a bedtime, and there is something to do at night. */
    fun introDue(context: Context): Boolean = !BuildConfig.IS_TV && !now(context).on &&
        !prefs(context).getBoolean(ASKED, false) && (Drive.connected(context) || catchupOffered(context))

    fun markAsked(context: Context) = prefs(context).edit().putBoolean(ASKED, true).apply()

    private fun read(context: Context): BedtimePlan {
        val usual = BedtimePlan()
        val p = prefs(context)
        return BedtimePlan(
            on = p.getBoolean("on", usual.on),
            from = p.getInt("from", usual.from),
            to = p.getInt("to", usual.to),
            playlists = p.getBoolean("playlists", usual.playlists),
            catchup = p.getBoolean("catchup", usual.catchup),
        )
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads the stored plan again; used by unit tests. */
    internal fun resetForTest() {
        plans.value = null
    }
}

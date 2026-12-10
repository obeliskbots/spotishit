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

/** What the web route does about a Spotify item the page is playing instead of the requested one. */
enum class ForeignAutoplayVerdict {
    /** Nothing to do. */
    NONE,

    /** The page is playing a foreign item. Pause the page; the request may still start. */
    PAUSE_PAGE,

    /** The foreign item stayed current past the grace period. The request is reported as unavailable. */
    REPORT_UNAVAILABLE,
}

/**
 * Decides, for one web-route request, when the page has moved to a different Spotify item than the one
 * the request named and the requested item has not produced any progress.
 *
 * The clock is reset when a request is dispatched. Its first observation records the progress counter
 * as the baseline. A request counts as started once that counter moves, and a started request is never
 * reported, so a Spotify context continuation after a real start is not affected.
 *
 * A foreign item is only considered while the page's route still names the requested item. A foreign
 * item that is playing is paused at once. A foreign item that stays current for [graceMs] causes the
 * request to be reported as unavailable, once. Advertisement holds are excluded by the caller through
 * [adHeld]; an advertisement is never treated as an unavailable track.
 */
class ForeignAutoplayClock(private val graceMs: Long = FOREIGN_GRACE_MS) {
    private var progressBase = -1L
    private var started = false
    private var foreignSinceMs = -1L
    private var paused = false
    private var reported = false

    /** Clears the clock for a new request. */
    fun reset() {
        progressBase = -1L
        started = false
        foreignSinceMs = -1L
        paused = false
        reported = false
    }

    /**
     * Records one page observation at [nowMs] and returns the action to take. [progress] is the start
     * progress counter of the route, [foreignCurrent] is true when the page's current item is not the
     * requested one, [foreignPlaying] is true when the page reports that item as playing,
     * [routeOnRequest] is true when the page route names the requested item, and [adHeld] is true while
     * an advertisement hold is active.
     */
    fun observe(
        nowMs: Long,
        progress: Long,
        foreignCurrent: Boolean,
        foreignPlaying: Boolean,
        routeOnRequest: Boolean,
        adHeld: Boolean,
    ): ForeignAutoplayVerdict {
        if (progressBase < 0L) progressBase = progress
        if (started || progress != progressBase) {
            started = true
            foreignSinceMs = -1L
            return ForeignAutoplayVerdict.NONE
        }
        if (!foreignCurrent || !routeOnRequest || adHeld) {
            foreignSinceMs = -1L
            return ForeignAutoplayVerdict.NONE
        }
        if (foreignSinceMs < 0L) foreignSinceMs = nowMs
        if (reported) return ForeignAutoplayVerdict.NONE
        if (nowMs - foreignSinceMs >= graceMs.coerceAtLeast(0L)) {
            reported = true
            return ForeignAutoplayVerdict.REPORT_UNAVAILABLE
        }
        if (foreignPlaying && !paused) {
            paused = true
            return ForeignAutoplayVerdict.PAUSE_PAGE
        }
        return ForeignAutoplayVerdict.NONE
    }

    companion object {
        /**
         * Milliseconds a foreign item may stay current, while the page is still on the requested route and the
         * request has not started, before the request is reported as unavailable. A switch that completes
         * within this time does not fail the request. The value is a judgment; it has not been measured
         * across many track switches. It sits well inside the 18 s start watchdog.
         */
        const val FOREIGN_GRACE_MS = 2000L
    }
}

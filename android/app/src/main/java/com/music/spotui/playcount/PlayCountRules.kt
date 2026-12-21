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

import kotlin.math.abs

/**
 * The decisions of [PlayCountMirror], kept free of Android so they can be unit tested. Times are
 * milliseconds.
 */
object PlayCountRules {
    /** The page is moved to Spotishit's position when the two differ by more than this. */
    const val DRIFT_MS = 3_000L

    /** Two alignments of the page are at least this far apart. */
    const val ALIGN_INTERVAL_MS = 10_000L

    /** Answers to a command sent to the page are expected within this time. */
    const val ECHO_MS = 2_500L

    /** A start of a track on the page is expected to show in its state within this time. */
    const val LAND_MS = 9_000L

    /** Track starts closer together than this (fast skips) are sent to the page as one. */
    const val START_DELAY_MS = 400L

    /** How many times one track is started on the page before it plays on Spotishit alone. */
    const val MAX_STARTS = 3

    /** The page is closed this long after the last mirrored song, to free its memory. */
    const val IDLE_UNLOAD_MS = 3 * 60_000L

    /**
     * How long the page may take to load and start a song before the time is counted as missed
     * by Spotify Catchup: a page that was closed loads in about 2 to 5 seconds, and up to
     * [MAX_STARTS] starts follow.
     */
    const val START_ALLOWANCE_MS = 20_000L

    /** How long the page may take to resume a song it already played before the time is counted as missed. */
    const val RESUME_ALLOWANCE_MS = 5_000L

    /** Why a song is not mirrored, or null when it is. */
    fun skipReason(
        enabled: Boolean,
        signedIn: Boolean,
        trackId: String?,
        providerLabel: String,
        speed: Float,
        online: Boolean,
        dataSaver: Boolean,
        supported: Boolean,
    ): String? = when {
        !enabled -> "setting off"
        !supported -> "this WebView cannot host the page"
        !signedIn -> "not signed in to Spotify"
        trackId.isNullOrEmpty() -> "no Spotify track"
        providerLabel.equals("Spotify web", ignoreCase = true) -> "already played by the Spotify web player"
        speed < MIN_PAGE_RATE - 0.001f || speed > MAX_PAGE_RATE + 0.001f ->
            "$REASON_SPEED_PREFIX${speed}x (the page plays from ${MIN_PAGE_RATE}x to ${MAX_PAGE_RATE}x)"
        !online -> REASON_OFFLINE
        dataSaver -> REASON_DATA_SAVER
        else -> null
    }

    /** [skipReason] when the phone has no internet connection. */
    const val REASON_OFFLINE = "offline"

    /** [skipReason] when Android's Data Saver holds background data on a metered network. */
    const val REASON_DATA_SAVER = "Data Saver is on"

    /** The start of [skipReason] when Spotishit plays at a speed the page does not follow. */
    const val REASON_SPEED_PREFIX = "playback speed "

    /**
     * The speeds the page follows: it plays the song at the listener's speed within this range
     * (the page script's rate command), so those listens are counted as they happen.
     */
    const val MIN_PAGE_RATE = 0.5f
    const val MAX_PAGE_RATE = 2f

    /**
     * Whether a song left uncounted for [reason] may be sent later by Spotify Catchup: the
     * connection or the playback speed kept the page from playing it, not a choice of the
     * listener (the setting, the battery mode, the account) or a source Spotify counts itself.
     */
    fun catchable(reason: String): Boolean =
        reason == REASON_OFFLINE || reason == REASON_DATA_SAVER || reason.startsWith(REASON_SPEED_PREFIX)

    /** The same track started again from the beginning (repeat one, or a replay at its end). */
    fun restarted(previousPositionMs: Long, durationMs: Long, positionMs: Long): Boolean =
        durationMs > 0L && previousPositionMs >= durationMs - 5_000L && positionMs < 3_000L

    /** Whether the page should be moved to [localMs] now. */
    fun shouldAlign(pageMs: Long, localMs: Long, sinceLastAlignMs: Long): Boolean =
        abs(pageMs - localMs) > DRIFT_MS && sinceLastAlignMs >= ALIGN_INTERVAL_MS

    /**
     * The page plays a track other than the one asked for while no command from another device
     * explains it: it went on by itself (its track ended first, or Spotify continued with related
     * tracks), so it is paused rather than followed.
     */
    fun wentOnByItself(pageUri: String?, wantUri: String, ad: Boolean, paused: Boolean, inGrace: Boolean): Boolean =
        !inGrace && !ad && !paused && pageUri != null && pageUri.startsWith("spotify:track:") && pageUri != wantUri

    /** A start waits at most this long for an advertisement item on the page to end. */
    const val AD_WAIT_MS = 120_000L

    /**
     * Whether a start that has not landed yet should wait instead of being sent again: the page
     * shows an advertisement item ([adShowing], since [adSince]) and has not for [AD_WAIT_MS].
     */
    fun waitForAd(adShowing: Boolean, adSince: Long, now: Long): Boolean =
        adShowing && adSince > 0L && now - adSince < AD_WAIT_MS

    /** Shortest time between two resumes of a paused advertisement item on the page. */
    const val AD_RESUME_GAP_MS = 4_000L

    /**
     * Whether a paused advertisement item may be resumed at [now], when it was last resumed at
     * [lastResumedAt] (0 for never). The gap keeps the page from being sent a resume with every
     * state report while the first one is still on its way.
     */
    fun resumeAd(now: Long, lastResumedAt: Long): Boolean =
        lastResumedAt <= 0L || now - lastResumedAt >= AD_RESUME_GAP_MS
}

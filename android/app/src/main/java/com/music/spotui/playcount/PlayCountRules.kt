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
        abs(speed - 1f) > 0.001f -> "playback speed ${speed}x (the page plays at 1x only)"
        !online -> "offline"
        dataSaver -> "Data Saver is on"
        else -> null
    }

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
}

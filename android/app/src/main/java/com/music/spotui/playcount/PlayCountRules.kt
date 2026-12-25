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

    /** The page's position is not compared again until this long after a change of its playback. */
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

    /**
     * The same track started again from the beginning (repeat one, or a replay at its end). It stood
     * at [previousPositionMs] at the last sample and may have played [playedMs] since; [endMs] is
     * where the recording that plays here ends, which can be seconds from Spotify's length. A song
     * that stands in the queue twice in a row is started again when the [nextRow] begins, which a
     * crossfade or a skip does before the end.
     */
    fun restarted(previousPositionMs: Long, endMs: Long, positionMs: Long, playedMs: Long = 0L, nextRow: Boolean = false): Boolean =
        (nextRow || (endMs > 0L && previousPositionMs + playedMs >= endMs - 5_000L)) &&
            positionMs < maxOf(3_000L, playedMs) && positionMs < previousPositionMs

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

    /**
     * The page went on to the song Spotishit plays next, a little before Spotishit did: both hold
     * the same list, and their ends of a song are not at the same moment. The page is then left
     * playing, and Spotishit arrives at that song within [AHEAD_MS].
     */
    fun aheadOfLocal(pageUri: String?, nextUri: String?, remainingMs: Long): Boolean =
        pageUri != null && pageUri == nextUri && remainingMs <= AHEAD_MS

    /** See [aheadOfLocal]. */
    const val AHEAD_MS = 8_000L

    /**
     * Whether the page is stopped just before its song ends. Its player would go on by itself, to
     * [pageNext] (null when that is Spotify's choice: its own shuffle order, or related songs after
     * a single one), and that song would be added to the account's history although nobody heard it.
     * The page plays on when [pageNext] is also what Spotishit plays next, and when it repeats its song.
     */
    fun stopsAtEnd(pageNext: String?, localNext: String?, repeatsSong: Boolean): Boolean =
        !repeatsSong && (pageNext == null || pageNext != localNext)

    /** See [stopsAtEnd]. */
    const val STOP_BEFORE_END_MS = 1_200L

    /** How long until a page at [positionMs] of a song of [durationMs] reaches the place where it stops, at [rate]. */
    fun untilStop(positionMs: Long, durationMs: Long, rate: Float): Long =
        ((durationMs - STOP_BEFORE_END_MS - positionMs).coerceAtLeast(0L) / rate.coerceAtLeast(0.25f)).toLong()

    /** Whether a page that stopped at the end of its song plays on, because Spotishit went back in that song. */
    fun playsOnAfterStop(localMs: Long, durationMs: Long): Boolean = durationMs - localMs >= AGAIN_LEFT_MS

    /**
     * Whether what the page plays is paused before a song is started there. A start takes a moment,
     * and longer when Spotify refuses it; until then the page would play on. On the [first] try the
     * song that Spotishit just left ([left]) may play until the new one takes its place.
     */
    fun stopsBeforeStart(pageUri: String?, wantUri: String, left: String?, ad: Boolean, paused: Boolean, first: Boolean): Boolean =
        wentOnByItself(pageUri, wantUri, ad, paused, inGrace = false) && !(first && pageUri == left)

    /** A page that shows another song than the one being started is given this long to change. */
    const val WRONG_START_MS = 1_000L

    /**
     * Whether a song that is loading on Spotishit still counts as playing for the page. A seek, a
     * skip or a slow connection keeps Spotishit loading for a moment; pausing the page each time
     * would show as a pause on the listener's other devices.
     */
    fun loadingCounts(loadingSinceMs: Long, now: Long): Boolean = loadingSinceMs > 0L && now - loadingSinceMs < LOADING_HOLD_MS

    /** See [loadingCounts]. */
    const val LOADING_HOLD_MS = 5_000L

    /** A song that starts over on the page stands within this time of its beginning. */
    const val FRESH_MS = 10_000L

    /**
     * Whether the page has been loading its song for so long, while the song plays on Spotishit,
     * that it is started there again. Moving the page's position does not end such a wait.
     */
    fun stalled(loadingSinceMs: Long, now: Long): Boolean = loadingSinceMs > 0L && now - loadingSinceMs >= STALL_MS

    /** See [stalled]. */
    const val STALL_MS = 12_000L

    /**
     * A page that lost Spotishit's song gets it again at most this often, and only while at least
     * [AGAIN_LEFT_MS] of the song is left.
     */
    const val AGAIN_GAP_MS = 30_000L
    const val AGAIN_LEFT_MS = 15_000L

    /** A song picked again on another device shows on the page within this time, this near its beginning. */
    const val REPLAY_MS = 4_000L
    const val REPLAY_START_MS = 2_500L

    /** A song that has played for less than this is not started again for it. */
    const val REPLAY_MIN_MS = 1_500L

    /** How long a request to play a song stands for the page's own report of it. */
    const val ASKED_MS = 5_000L

    /**
     * While Spotishit plays a song that had begun on the page, no device plays anything on the
     * account for this long: the song is started on the page again. The page had shown what another
     * device of the phone played, for example after the connection came back.
     */
    const val IDLE_PAGE_MS = 5_000L

    /** A page that stopped although nothing asked for it is resumed after this long, at most every [STOPPED_GAP_MS]. */
    const val STOPPED_MS = 2_500L
    const val STOPPED_GAP_MS = 15_000L

    /**
     * Whether a pause, resume or seek may be sent to the page. The page's player controls act on the
     * account's active device, so while another device is the active one they would change that
     * device's playback. [pageActive] is the page's last word on it (null: not known yet), and
     * [playsElsewhere] what Spotishit's own Connect device was told, which can be earlier.
     */
    fun mayControl(pageActive: Boolean?, playsElsewhere: Boolean): Boolean = pageActive != false && !playsElsewhere

    /**
     * Whether an answer with [status] to the request [url] of the page means that Spotify gives this
     * phone no licence for a song. The page then plays nothing of it and goes on to the next song.
     */
    fun licenceRefused(url: String, status: Int): Boolean =
        status == 403 && url.contains("/widevine-license/") && url.substringBefore('?').endsWith("/license")

    /** After this many songs in a row that got no licence, the next one is started on the page once instead of twice. */
    const val REFUSED_SONGS = 2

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

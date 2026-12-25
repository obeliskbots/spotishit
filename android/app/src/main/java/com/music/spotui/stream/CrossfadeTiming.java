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

package com.music.spotui.stream;

/** Pure timing decisions shared by gapless preparation and host tests. */
public final class CrossfadeTiming {
    /** Smallest window in which the next track is resolved and prepared before the boundary. */
    public static final long MIN_PREPARE_WINDOW_MS = 30000L;

    private CrossfadeTiming() { }

    /** How long [songMs] of a song take by the clock while it plays at [speed]. */
    public static long clockTime(long songMs, float speed) {
        return speed > 0f ? Math.round(songMs / (double) speed) : songMs;
    }

    /** How much of a song is heard within [clockMs] by the clock while it plays at [speed]. */
    public static long songTime(long clockMs, float speed) {
        return speed > 0f ? Math.round(clockMs * (double) speed) : clockMs;
    }

    /**
     * Returns how long before the end of the outgoing track the next track starts to be resolved
     * and prepared. The window covers the configured overlap plus the time a resolution needs, and
     * it is never shorter than [MIN_PREPARE_WINDOW_MS].
     */
    public static long prepareWindow(int fadeMs) {
        return Math.max(MIN_PREPARE_WINDOW_MS, Math.max(0, fadeMs) + 25000L);
    }

    /**
     * Returns true while the outgoing track is inside the prepare window and a following track
     * exists. The next track is then resolved and prepared on a standby player, so the boundary is
     * served from a ready player instead of starting a resolution after the last sample.
     */
    public static boolean shouldPrepare(int fadeMs, long remainingMs, boolean hasNext) {
        return hasNext && remainingMs > 0 && remainingMs <= prepareWindow(fadeMs);
    }

    /**
     * Playback position after which eager next-track standby preparation may begin on capable
     * phones, so skipping mid-track adopts an already-prepared player immediately.
     */
    public static final long EAGER_STANDBY_AFTER_MS = 1500L;

    /**
     * Returns true when the standby player for the next queued track should be resolved and
     * prepared. With [eagerSkipStandby] enabled, preparation begins shortly after the current
     * track starts playing so manual skips and crossfades both transition instantly.
     */
    public static boolean shouldPrepareStandby(
            int fadeMs,
            long positionMs,
            long remainingMs,
            boolean hasNext,
            boolean eagerSkipStandby
    ) {
        if (!hasNext || remainingMs <= 0) return false;
        if (shouldPrepare(fadeMs, remainingMs, true)) return true;
        return eagerSkipStandby && positionMs >= EAGER_STANDBY_AFTER_MS;
    }

    /**
     * Returns true when an active multi-second crossfade should abort because the outgoing track
     * was paused before ending. Immediate standby handoffs ([fadeMs] <= 0, such as gapless end or
     * manual skips) pause the outgoing player intentionally and must never abort here.
     */
    public static boolean shouldAbortFadeForPausedOutgoing(
            int fadeMs,
            boolean outgoingPlayWhenReady,
            int outgoingPlaybackState
    ) {
        return fadeMs > 0 && !outgoingPlayWhenReady && outgoingPlaybackState != 4;
    }

    /**
     * The length of a blend into a song that lasts [incomingMs] by the clock (0 when unknown): at
     * most half of that song, so a short one is not over before it is the current song.
     */
    public static int fadeInto(int fadeMs, long incomingMs) {
        return incomingMs > 0 ? (int) Math.min(fadeMs, incomingMs / 2) : fadeMs;
    }

    /** How far before the start of its blend a song may be without the listener having gone back. */
    private static final long WENT_BACK_MS = 500L;

    /**
     * Returns true when a running blend must end because the listener wants to go on hearing the
     * outgoing song: it repeats now, or it was moved from the blend, which began at [mixOutAtMs]
     * of the song, back to an earlier [positionMs].
     */
    public static boolean shouldAbortFadeForStayingOutgoing(int fadeMs, long mixOutAtMs, long positionMs, boolean repeatsSong) {
        return fadeMs > 0 && (repeatsSong || positionMs < mixOutAtMs - WENT_BACK_MS);
    }

    /** Longest interval between checks while playing far from any prepare or fade boundary. */
    public static final long MAX_PLAYING_WAIT_MS = 15000L;

    /**
     * Computes the delay until the next [CrossfadeStart] check while playback is active. Instead
     * of waking every second across a multi-minute track, this sleeps directly toward the next
     * meaningful boundary (eager standby, prepare window, or crossfade launch).
     */
    public static long nextPlayingDelayMs(
            int fadeMs,
            long positionMs,
            long remainingMs,
            long aheadWindowMs,
            boolean eagerStandby,
            boolean standbyPresent,
            boolean standbyReady
    ) {
        long window = prepareWindow(fadeMs);
        if (!shouldPrepareStandby(fadeMs, positionMs, remainingMs, true, eagerStandby)) {
            long untilEager = eagerStandby ? (EAGER_STANDBY_AFTER_MS - positionMs) : Long.MAX_VALUE;
            long untilWindow = Math.min(remainingMs - window, remainingMs - aheadWindowMs) - 500L;
            long until = Math.min(untilEager, untilWindow);
            return Math.max(250L, Math.min(MAX_PLAYING_WAIT_MS, until));
        }
        if (fadeMs > 0) {
            if (remainingMs <= fadeMs + 500L) return 25L;
            if (standbyPresent && standbyReady) {
                return Math.max(100L, Math.min(MAX_PLAYING_WAIT_MS, remainingMs - fadeMs - 500L));
            }
            return remainingMs <= fadeMs + 2500L ? 100L : 500L;
        }
        if (standbyPresent && standbyReady) {
            return MAX_PLAYING_WAIT_MS;
        }
        return remainingMs <= 5000L ? 100L : 500L;
    }

    /**
     * Returns true when the watch loop starts the overlapping crossfade on the standby player.
     *
     * A zero overlap setting never starts here. The request path commits the standby instead, once
     * the queue rules have chosen the next row (see {@link CrossfadeStart#adoptStandby}), so the
     * incoming track begins at position 0 with no overlap and no silent gap.
     */
    public static boolean shouldStart(int fadeMs, long remainingMs, boolean ready, boolean outgoingPlaying) {
        if (fadeMs <= 0) return false;
        return ready && outgoingPlaying && remainingMs <= fadeMs;
    }
}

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
package com.music.spotui.lyrics;

/**
 * Scheduling intervals and rate-limit rules for {@link BackgroundMemory}'s screen-off file
 * reclaim. Kept free of Android framework initializers so host unit tests execute the same rules.
 */
final class BackgroundMemoryPolicy {
    /**
     * Cumulative follow-up delays (relative to completion of screen-off reclaim) for checking
     * whether track startup or playback code pages re-faulted after initial reclaim.
     */
    static final long[] SCREEN_OFF_FOLLOWUP_DELAYS_MS = { 10_000L, 21_000L, 46_000L };

    /**
     * Cumulative follow-up delays (relative to a screen-off track change) so clean file pages
     * faulted during track setup, decoding and next-track buffering are trimmed once work settles.
     */
    static final long[] TRACK_FOLLOWUP_DELAYS_MS = { 9_000L, 20_000L, 32_000L, 55_000L };

    static final long MIN_DROP_CLEAN_INTERVAL_MS = 10_000L;

    /**
     * Debug.getPss() excludes ~8-14 MiB of device graphics/GL accounting on low-RAM phones, so
     * leave headroom to keep total PSS below 97,656 KiB (100 MB decimal).
     */
    static final long SCREEN_OFF_PSS_LIMIT_KIB = 78L * 1024L;

    private BackgroundMemoryPolicy() {}

    /** Returns the incremental delay before running {@code nextStage}, or {@code -1} when done. */
    static long nextCheckDelayMs(long[] schedule, int nextStage) {
        if (schedule == null || nextStage < 0 || nextStage >= schedule.length) return -1L;
        long previous = nextStage == 0 ? 0L : schedule[nextStage - 1];
        long delta = schedule[nextStage] - previous;
        return delta > 0L ? delta : -1L;
    }

    /**
     * Returns whether a rate-limited screen-off file reclaim should drop clean code pages for the
     * current {@code Debug.getPss()} reading.
     */
    static boolean shouldRunScreenOffDropClean(
            boolean screenOffCodeDropped,
            boolean lowRamScreenOff,
            boolean playing,
            long pssKiB,
            long nowMs,
            long lastDropAtMs) {
        if (!screenOffCodeDropped || !lowRamScreenOff || !playing) return false;
        if (pssKiB <= SCREEN_OFF_PSS_LIMIT_KIB) return false;
        return lastDropAtMs == 0L || nowMs - lastDropAtMs >= MIN_DROP_CLEAN_INTERVAL_MS;
    }
}

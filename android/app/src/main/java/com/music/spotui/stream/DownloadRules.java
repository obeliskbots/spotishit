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

/**
 * Decision rules for plugin downloads: when a transfer counts as stalled, when it is retried, how
 * long a row may stay in progress and the short message shown for each kind of failure. These are
 * pure functions so that they can be tested without Android.
 */
public final class DownloadRules {

    /** The kinds of failure a plugin download can end with. */
    public enum Failure { STALLED, UNAVAILABLE, NETWORK, SAVE_TIMED_OUT, SAVE_FAILED, OTHER }

    /**
     * A transfer with no bytes and no progress for this long is stalled. The host dispatcher uses
     * the same value as its download watchdog.
     */
    public static final long STALL_MS = 60_000L;

    /** Attempts made for one request before it is reported as failed (the first try and one retry). */
    public static final int MAX_ATTEMPTS = 2;

    /**
     * The longest time one row may stay in progress. It covers the attempts and the save, and is
     * used by {@link DownloadRows#expire(long, long)} as a last bound.
     */
    public static final long ROW_LIMIT_MS = 300_000L;

    /** The longest time the save of a finished transfer may take before the row is failed. */
    public static final long SAVE_LIMIT_MS = 120_000L;

    private DownloadRules() { }

    /** True when no activity has been seen for [stallMs] or longer. A non-positive limit never stalls. */
    public static boolean stalled(long lastActivityMs, long nowMs, long stallMs) {
        return stallMs > 0L && nowMs - lastActivityMs >= stallMs;
    }

    /**
     * True when a failed attempt should be tried again. Only a stalled transfer is retried, and only
     * while [attempt] (1 for the first try) is below [MAX_ATTEMPTS].
     */
    public static boolean shouldRetry(Failure failure, int attempt) {
        return failure == Failure.STALLED && attempt >= 1 && attempt < MAX_ATTEMPTS;
    }

    /** The short message shown with a failed row. */
    public static String message(Failure failure) {
        switch (failure) {
            case STALLED: return "Download stalled. Try again.";
            case UNAVAILABLE: return "No download source has this track.";
            case NETWORK: return "Couldn't reach the download source.";
            case SAVE_TIMED_OUT: return "Saving took too long. Try again.";
            case SAVE_FAILED: return "Couldn't save the file.";
            default: return "Download failed. Try again.";
        }
    }
}

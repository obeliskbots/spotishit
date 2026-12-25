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

import android.content.Context;

/**
 * The sleep timer as the queue's Timer button uses it: stop the music after a number of minutes
 * or at the end of the current song, with the fade-out set under Settings. A thin public view of
 * the timer kept by {@link Tune}.
 */
public final class SleepTimer {
    public static final int OFF = Tune.SLEEP_OFF, MINUTES = Tune.SLEEP_TIMER, END_OF_SONG = Tune.SLEEP_SONG;

    private SleepTimer() { }

    /** {@link #OFF}, {@link #MINUTES} or {@link #END_OF_SONG}. */
    public static int mode() { return Tune.sleepMode; }

    /** Milliseconds until the music stops, or -1 when unknown (end of song before it is measured). */
    public static long remainingMs() { return Tune.sleepMode == Tune.SLEEP_OFF ? 0 : Tune.sleepLeft(); }

    /** Stops the music after [minutes]. */
    public static void start(Context c, int minutes) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_TIMER, Math.max(1, minutes));
        Controls.refreshButtons();
    }

    /** Stops the music when the current song ends. */
    public static void endOfSong(Context c) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_SONG, 0);
        Controls.refreshButtons();
    }

    /** Turns the timer off. */
    public static void off(Context c) {
        Tune.sleep(c.getApplicationContext(), Tune.SLEEP_OFF, 0);
        Controls.refreshButtons();
    }

    /** Adds [minutes] to a running timer. */
    public static void extend(int minutes) { Tune.sleepAdd(minutes); }

    /** The last duration chosen, in minutes (30 when none). */
    public static int lastMinutes(Context c) {
        int last = Tune.prefs(c).getInt("sleep_last", 30);
        return last > 0 ? last : 30;
    }

    /**
     * Tells a song that played to its end from one the listener skipped, for {@link #END_OF_SONG}.
     * A blend starts the next song some seconds before the end, so the last 15 seconds count as it.
     */
    static final class SongEnd {
        private static final long NEAR_MS = 15_000, RECENT_MS = 3_000;
        private boolean near;
        private long nearAt;

        /** Notes the time left in the song, -1 when its length is unknown; called about once a second. */
        void seen(long leftMs, boolean playing, long now) {
            if (leftMs < 0 ? playing : leftMs <= NEAR_MS) { near = true; nearAt = now; }
        }

        /** Whether the song was at its end just before [now]. */
        boolean reached(long now) { return near && now - nearAt <= RECENT_MS; }

        void reset() { near = false; }
    }

    /** A clock text such as 12:05 for [ms]. */
    public static String clock(long ms) { return Tune.clock(ms); }
}

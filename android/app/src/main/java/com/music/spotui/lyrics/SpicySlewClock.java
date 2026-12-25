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
 * The playback position between two reports of the player. A small difference to a new report is made
 * up by running a little faster or slower, so that the words neither jump nor go back.
 */
public final class SpicySlewClock {
    /** A report older than this is not used, and the clock stands still this long after the last one. */
    private static final long REPORT_LASTS_MS = 1500;

    /** After a gap this long the clock takes the reported position as it is. */
    private static final long GAP_MS = 2000;

    /** How much two reported lengths of the same song may differ. */
    private static final long LENGTH_TOLERANCE_MS = 1500;

    /** How far behind the end a reported position may lie. */
    private static final long END_TOLERANCE_MS = 1000;

    private static final double FASTEST_SPEED = 4;

    /** Differences up to this many milliseconds are left. */
    private static final double SMALL_ERROR_MS = 20;

    /** A larger difference is made up in this time, but at most at this change of speed. */
    private static final double CATCH_UP_MS = 1200;
    private static final double LARGEST_CORRECTION = .2;

    /** The position at {@link #anchoredAt}, and how fast it moves on from there. */
    private double anchor;
    private double velocity;
    private long anchoredAt;

    private long reportedAt;
    private long length;
    private long sequence = -1;
    private long seek = -1;
    private long revision;
    private boolean valid;
    private boolean moving;

    /**
     * Takes a report of the player made at {@code at}; {@code seek} changes with each jump. Returns
     * false for one that is late, out of order or not possible.
     */
    public boolean offer(
            long sequence,
            long seek,
            double position,
            long length,
            long at,
            long now,
            boolean playing,
            double speed) {
        if (sequence <= this.sequence || at < reportedAt || at > now || now - at > REPORT_LASTS_MS) {
            return false;
        }
        if (length <= 0 || !Double.isFinite(position)
                || position < 0 || position > length + END_TOLERANCE_MS) {
            return false;
        }
        if (!Double.isFinite(speed) || speed <= 0 || speed > FASTEST_SPEED) return false;

        double target = Math.min(length, position + (playing ? (now - at) * speed : 0));
        double current = position(now);
        boolean jumped = !valid
                || seek != this.seek
                || now - reportedAt > GAP_MS
                || Math.abs(length - this.length) > LENGTH_TOLERANCE_MS;
        if (jumped) revision++;
        anchor = jumped || !playing ? target : current;
        velocity = playing ? speed + correction(target - anchor) : 0;
        anchoredAt = now;
        reportedAt = at;
        this.length = length;
        this.sequence = sequence;
        this.seek = seek;
        valid = true;
        moving = playing;
        return true;
    }

    private static double correction(double error) {
        if (Math.abs(error) <= SMALL_ERROR_MS) return 0;
        return Math.max(-LARGEST_CORRECTION, Math.min(LARGEST_CORRECTION, error / CATCH_UP_MS));
    }

    public double position(long now) {
        if (!valid) return 0;
        long elapsed = Math.max(0, Math.min(REPORT_LASTS_MS, now - anchoredAt));
        return Math.max(0, Math.min(length, anchor + elapsed * velocity));
    }

    /** How fast the position moves now; 0 while it stands still. */
    public double rate(long now) {
        return valid && moving && now - anchoredAt < REPORT_LASTS_MS ? velocity : 0;
    }

    public boolean valid() {
        return valid;
    }

    /** Changes whenever the position jumps. */
    public long revision() {
        return revision;
    }

    public void reset() {
        valid = false;
        moving = false;
        sequence = -1;
        seek = -1;
        reportedAt = 0;
        revision++;
    }
}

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

import java.util.ArrayDeque;

/**
 * The player's position with the steps of audio offload removed. With offload the player reports
 * its position in steps of about a quarter second, always at or behind the true position, so the
 * largest (reading - speed x time) of the last two seconds is the closest estimate.
 */
final class OffloadClock {
    /** How long a reading counts. */
    private static final long WINDOW_MS = 2000;

    /** A reading this far behind the estimate is a seek back or a stall. */
    private static final double RESTART_MS = 400;

    /** The estimate is never more than this ahead of the reading. */
    private static final long AHEAD_MS = 350;

    /** The readings that count: their time, and the position they give for time 0. */
    private final ArrayDeque<double[]> samples = new ArrayDeque<>();

    private String track = "";
    private float speed = 1;

    /**
     * The estimate for the position {@code reported} at {@code now}. A reading well behind it, a
     * new track, a new speed or a pause starts over.
     */
    long smooth(long reported, long now, boolean playing, String id, float newSpeed) {
        if (!playing || !id.equals(track) || Math.abs(newSpeed - speed) > 0.001f) {
            samples.clear();
            track = id;
            speed = newSpeed;
            if (!playing) return reported;
        }
        double offset = reported - (double) newSpeed * now;
        double best = largest();
        if (best != Double.NEGATIVE_INFINITY && offset < best - RESTART_MS) samples.clear();
        samples.addLast(new double[] {now, offset});
        while (samples.size() > 1 && now - samples.peekFirst()[0] > WINDOW_MS) {
            samples.removeFirst();
        }
        long estimate = (long) (largest() + (double) newSpeed * now);
        return Math.max(reported, Math.min(reported + AHEAD_MS, estimate));
    }

    private double largest() {
        double best = Double.NEGATIVE_INFINITY;
        for (double[] sample : samples) best = Math.max(best, sample[1]);
        return best;
    }
}

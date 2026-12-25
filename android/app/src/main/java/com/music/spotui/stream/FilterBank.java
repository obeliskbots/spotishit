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

import java.util.Arrays;

/**
 * Second-order filters that follow each other. They share one array for what they remember, which
 * keeps the loop over them short; a single filter is a {@link Filter}.
 */
final class FilterBank {
    /** The values b0, b1, b2, a1 and a2 of each filter. */
    private final double[][] filters;

    private int count;

    /** Two values for each filter, all filters of the first channel first. */
    private double[] state = new double[0];

    /** A bank with room for [most] filters; it is empty at first. */
    FilterBank(int most) {
        filters = new double[most][5];
        setChannels(2);
    }

    /** Begins afresh with another number of channels. */
    void setChannels(int channels) {
        state = new double[channels * 2 * filters.length];
    }

    int count() {
        return count;
    }

    boolean isFull() {
        return count == filters.length;
    }

    /** Takes every filter out. */
    void empty() {
        count = 0;
        clear();
    }

    /** Adds a filter and returns its values, to be filled in. */
    double[] add() {
        return filters[count++];
    }

    /** Forgets the sound that has passed so far. */
    void clear() {
        Arrays.fill(state, 0);
    }

    /** The sample [x] of [channel] after every filter. */
    double run(double x, int channel) {
        double[] state = this.state;
        int at = channel * 2 * filters.length;
        for (int i = 0; i < count; i++, at += 2) {
            double[] k = filters[i];
            double y = k[0] * x + state[at];
            state[at] = k[1] * x - k[3] * y + state[at + 1];
            state[at + 1] = k[2] * x - k[4] * y;
            x = y;
        }
        return x;
    }
}

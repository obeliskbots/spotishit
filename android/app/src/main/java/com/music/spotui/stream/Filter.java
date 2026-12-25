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

/** A second-order filter with a state of its own for every channel. */
final class Filter {
    /** The values b0, b1, b2, a1 and a2, as the designs in {@link SoundProcessor} write them. */
    final double[] k = new double[5];

    /** The two values that the filter remembers for each channel. */
    private double[] one = new double[2];

    private double[] two = new double[2];

    /** Begins afresh with another number of channels. */
    void setChannels(int channels) {
        one = new double[channels];
        two = new double[channels];
    }

    /** Forgets the sound that has passed so far. */
    void clear() {
        Arrays.fill(one, 0);
        Arrays.fill(two, 0);
    }

    /** The sample [x] of [channel] after the filter. */
    double run(double x, int channel) {
        double y = k[0] * x + one[channel];
        one[channel] = k[1] * x - k[3] * y + two[channel];
        two[channel] = k[2] * x - k[4] * y;
        return y;
    }
}

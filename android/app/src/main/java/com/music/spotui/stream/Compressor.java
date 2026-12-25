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

/** The compressor of the sound effects: it turns loud passages down and everything up. */
final class Compressor {
    /** The gain is worked out once in this many frames. */
    private static final int FRAMES_PER_STEP = 16;

    private boolean active;
    private double threshold;
    private double slope;
    private double makeup;
    private double attack;
    private double release;

    private double envelope;
    private double gain = 1;
    private int frames;

    boolean active() {
        return active;
    }

    /** Sets how strong it is, from 0 (off) to 1. */
    void configure(float amount, int rate) {
        active = amount > 0 && rate > 0;
        if (!active) {
            gain = 1;
            envelope = 0;
            return;
        }
        threshold = -12 - 16 * amount;
        slope = 1 - 1 / (1.5 + 3.5 * amount);
        makeup = -threshold * slope * 0.55;
        attack = 1 - Math.exp(-1.0 / (0.008 * rate));
        release = 1 - Math.exp(-1.0 / (0.3 * rate));
    }

    void clear() {
        envelope = 0;
        gain = 1;
        frames = 0;
    }

    /** Works on one [frame] whose highest sample is [peak], and returns the peak after it. */
    double run(float[] frame, int channels, double peak) {
        double speed = peak > envelope ? attack : release;
        envelope = envelope + (peak - envelope) * speed;
        if (++frames >= FRAMES_PER_STEP) {
            frames = 0;
            double over = 20 * Math.log10(envelope + 1e-9) - threshold;
            gain = Math.pow(10, ((over > 0 ? -over * slope : 0) + makeup) / 20);
        }
        for (int c = 0; c < channels; c++) {
            frame[c] *= (float) gain;
        }
        return peak * gain;
    }
}

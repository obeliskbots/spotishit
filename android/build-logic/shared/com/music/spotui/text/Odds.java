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

package com.music.spotui.text;

/**
 * Converts between probabilities and opinions. An opinion is the logarithm of the odds times
 * {@link #ONE}, so 0 stands for one half, and opinions can be added up.
 */
final class Odds {
    static final int ONE = 256;

    private static final int LIMIT = 2047;
    /** No probability is closer to 0 or 65536 than this. */
    private static final int LEAST = 48;
    /** The odds of the opinion 1: e to the power of 1/{@link #ONE}. */
    private static final double STEP = 1.0039138893383475;

    /** The probability of 65536 for each opinion from -{@link #LIMIT} on. */
    private static final int[] LIKELY = new int[2 * LIMIT + 1];
    /** The opinion for each probability of 4096. */
    private static final int[] OPINIONS = new int[4096];

    static {
        // Only basic arithmetic: its results are the same on every computer and phone.
        double odds = 1;
        for (int opinion = 0; opinion <= LIMIT; opinion++) {
            int likely = Math.min((int) (65536 * odds / (1 + odds)), 65536 - LEAST);
            LIKELY[LIMIT + opinion] = likely;
            LIKELY[LIMIT - opinion] = 65536 - likely;
            odds *= STEP;
        }
        int opinion = -LIMIT;
        for (int i = 0; i < OPINIONS.length; i++) {
            while (opinion < LIMIT && likely(opinion) < i * 16 + 8) opinion++;
            OPINIONS[i] = opinion;
        }
    }

    private Odds() { }

    /** The probability of 65536 that {@code opinion} stands for. */
    static int likely(int opinion) {
        return LIKELY[Math.max(-LIMIT, Math.min(opinion, LIMIT)) + LIMIT];
    }

    /** The opinion that stands for the probability {@code likely} of 65536. */
    static int opinion(int likely) {
        return OPINIONS[likely >>> 4];
    }
}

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
 * Measures how loud a song is, in LUFS as described in ITU-R BS.1770. The energy of each block of
 * 0.4 seconds is kept in a histogram, so a whole song takes up no more memory than its beginning.
 */
final class LoudnessMeter {
    private static final int BINS = 160;
    private static final float BIN_DB = 0.5f;

    /** Quieter blocks are silence and do not count. */
    private static final float SILENCE = -70f;

    /** The value that stands for an energy of 1. */
    private static final double OFFSET = -0.691;

    /** With fewer blocks than this the loudness is not known yet. */
    private static final int FEWEST_BLOCKS = 3;

    /** The two filters that follow the sensitivity of the ear. */
    private final Filter presence = new Filter();

    private final Filter highPass = new Filter();

    private final double[] binEnergy = new double[BINS];
    private final int[] binCount = new int[BINS];
    private int blocks;

    private double blockEnergy;
    private int blockFrames;
    private int blockSize;
    private long measuredFrames;

    /** The loudness after {@link #knownBlocks} blocks. */
    private float known = Float.NaN;

    private int knownBlocks = -1;

    /** Prepares for sound in another format; what was measured stays. */
    void setFormat(int rate, int channels) {
        presence.setChannels(channels);
        highPass.setChannels(channels);
        SoundProcessor.kWeighting(rate, new double[][] {presence.k, highPass.k});
        blockSize = Math.max(1, rate * 2 / 5);
    }

    /** Forgets the sound that has passed the filters, but not what was measured. */
    void clearFilters() {
        presence.clear();
        highPass.clear();
    }

    /** Begins with another song. */
    void clear() {
        Arrays.fill(binEnergy, 0);
        Arrays.fill(binCount, 0);
        blocks = 0;
        blockEnergy = 0;
        blockFrames = 0;
        measuredFrames = 0;
        knownBlocks = -1;
        known = Float.NaN;
    }

    long measuredFrames() {
        return measuredFrames;
    }

    void add(float[] frame, int channels) {
        double sum = 0;
        int count = Math.min(channels, 2);
        for (int c = 0; c < count; c++) {
            double x = highPass.run(presence.run(frame[c], c), c);
            sum += x * x;
        }
        if (channels == 1) sum *= 2;
        blockEnergy += sum;
        if (++blockFrames >= blockSize) {
            addBlock(blockEnergy / blockFrames);
            blockEnergy = 0;
            blockFrames = 0;
        }
        measuredFrames++;
    }

    private void addBlock(double energy) {
        if (energy <= 0) return;
        double loudness = loudnessOf(energy);
        if (loudness < SILENCE) return;
        int bin = (int) Math.min(BINS - 1, Math.max(0, (loudness - SILENCE) / BIN_DB));
        binEnergy[bin] += energy;
        binCount[bin]++;
        blocks++;
    }

    private static double loudnessOf(double energy) {
        return OFFSET + 10 * Math.log10(energy);
    }

    /** The loudness so far, or NaN at the beginning of a song. */
    float current() {
        if (blocks != knownBlocks) {
            knownBlocks = blocks;
            known = blocks >= FEWEST_BLOCKS ? integrated() : Float.NaN;
        }
        return known;
    }

    /**
     * The loudness of everything measured, or NaN without any block. Blocks that are more than 10
     * LU quieter than the average do not count, so a quiet passage does not make a song quiet.
     */
    float integrated() {
        if (blocks == 0) return Float.NaN;
        double total = 0;
        for (double energy : binEnergy) {
            total += energy;
        }
        double gate = loudnessOf(total / blocks) - 10;
        double loud = 0;
        int kept = 0;
        for (int i = 0; i < BINS; i++) {
            if (binCount[i] == 0 || loudnessOf(binEnergy[i] / binCount[i]) < gate) continue;
            loud += binEnergy[i];
            kept += binCount[i];
        }
        return kept == 0 ? Float.NaN : (float) loudnessOf(loud / kept);
    }
}

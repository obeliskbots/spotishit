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

package com.music.spotui.automix;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Measures the loudness of a song while it plays, for Automix.
 *
 * One meter belongs to the sound processor of one player. Every flush of the audio pipeline (a
 * new song, a seek, a crossfade start) begins a new run. A run records two levels every
 * {@link #HOP_MS} milliseconds: the whole signal and its low end (below about 120 Hz). The main
 * thread places each run on the song's timeline through {@link #observe}, and a finished run
 * that is placed and belongs to a known song is handed to {@link AutomixStore}.
 *
 * Samples arrive on the playback thread. The main thread only reads volatile counters and the
 * level arrays, so a reader can at most see a slightly older state.
 */
public final class AutomixMeter {
    /** Length of one measured step. */
    public static final int HOP_MS = 10;
    /** Longest run that is recorded (20 minutes). */
    static final int MAX_HOPS = 20 * 60 * (1000 / HOP_MS);
    /** Shortest run that is worth keeping (3 seconds). */
    static final int MIN_HOPS = 300;
    /** Marks a run whose start on the song's timeline could not be confirmed. */
    public static final long UNKNOWN = Long.MIN_VALUE;

    private volatile int runId;
    private volatile String track;
    private volatile int hops;
    private volatile byte[] level = new byte[0], low = new byte[0];
    private final int[] histogram = new int[256];
    private final Object histogramLock = new Object();
    private int rate, hopFrames, inHop;
    private double sum, lowSum, lp1, lp2, lpCoefficient;
    private volatile long framesInRun;
    private volatile int anchoredRun = -1;
    private volatile long anchorMs = UNKNOWN;
    private volatile long durationMs;
    private volatile boolean broken;

    /** Ends the current run and starts a new one for audio at [sampleRate]. */
    public void flush(int sampleRate) {
        finish(false);
        begin(sampleRate);
    }

    /** Ends the current run at the end of the stream. */
    public void end() {
        finish(true);
        begin(rate);
    }

    /** Ends the current run when the processor is released. */
    public void reset() {
        finish(false);
        begin(0);
    }

    /** Names the song the current run belongs to, once the processor has confirmed it. */
    public void track(String key) {
        String current = track;
        if (current == null) track = key;
        else if (key == null || !current.equals(key)) broken = true;
    }

    /**
     * Marks the run as unusable when the processor is asked for another song without a flush
     * (a gapless change inside one player), because its later samples belong to that song.
     */
    public void wanted(String key) {
        String current = track;
        if (current != null && key != null && current != key && !current.equals(key)) broken = true;
    }

    private void begin(int sampleRate) {
        rate = Math.max(0, sampleRate);
        hopFrames = Math.max(1, rate * HOP_MS / 1000);
        double cutoff = 120.0;
        lpCoefficient = rate > 0 ? 1 - Math.exp(-2 * Math.PI * cutoff / rate) : 0;
        sum = 0;
        lowSum = 0;
        lp1 = 0;
        lp2 = 0;
        inHop = 0;
        synchronized (histogramLock) { Arrays.fill(histogram, 0); }
        level = new byte[rate > 0 ? 6000 : 0];
        low = new byte[level.length];
        hops = 0;
        framesInRun = 0;
        track = null;
        broken = false;
        anchorMs = UNKNOWN;
        durationMs = 0;
        runId = runId + 1;
    }

    private void finish(boolean ended) {
        int count = hops;
        String key = track;
        long start = anchorMs;
        if (count >= MIN_HOPS && key != null && !broken && anchoredRun == runId && start != UNKNOWN && start >= 0) {
            AutomixStore.offer(new Run(key, start, durationMs, ended, level, low, count));
        }
        hops = 0;
    }

    /** Adds one frame of [channels] float samples. */
    public void add(float[] frame, int channels) {
        if (rate <= 0) return;
        float sumFrame = 0f;
        for (int c = 0; c < channels; c++) sumFrame += frame[c];
        sample(sumFrame / channels);
    }

    /**
     * Adds [frames] frames read from [buffer] at absolute byte [position] without changing the
     * buffer. Samples are 16-bit integers or 32-bit floats.
     */
    public void feed(ByteBuffer buffer, int position, int frames, int channels, boolean floats) {
        if (rate <= 0) return;
        int width = floats ? 4 : 2;
        int at = position;
        for (int f = 0; f < frames; f++) {
            float sumFrame = 0f;
            for (int c = 0; c < channels; c++) {
                sumFrame += floats ? buffer.getFloat(at) : buffer.getShort(at) / 32768f;
                at += width;
            }
            sample(sumFrame / channels);
        }
    }

    private void sample(float mono) {
        double m = mono;
        sum += m * m;
        lp1 += lpCoefficient * (m - lp1);
        lp2 += lpCoefficient * (lp1 - lp2);
        lowSum += lp2 * lp2;
        if (++inHop >= hopFrames) closeHop();
    }

    private void closeHop() {
        int count = hops;
        if (count < MAX_HOPS) {
            byte[] levels = level, lows = low;
            if (count >= levels.length) {
                int size = Math.min(MAX_HOPS, Math.max(6000, levels.length * 2));
                levels = Arrays.copyOf(levels, size);
                lows = Arrays.copyOf(lows, size);
                level = levels;
                low = lows;
            }
            byte q = AutomixLevels.quantize(10 * Math.log10(sum / inHop + 1e-12));
            levels[count] = q;
            lows[count] = AutomixLevels.quantize(10 * Math.log10(lowSum / inHop + 1e-12));
            if (q != 0) synchronized (histogramLock) { histogram[q & 0xff]++; }
            hops = count + 1;
            framesInRun = (long) (count + 1) * hopFrames;
        }
        sum = 0;
        lowSum = 0;
        inHop = 0;
    }

    /**
     * Places the current run on the song's timeline. Called on the main thread with the player's
     * position and length. Audio reaches the processor ahead of the speaker by the output buffer,
     * so a run that began at [expectedStartMs] shows a start between a little under that value and
     * the value itself. A run that does not fit is kept out of the store.
     *
     * @return true when this call placed the run
     */
    public boolean observe(long positionMs, long lengthMs, long expectedStartMs) {
        int id = runId;
        int sampleRate = rate;
        if (sampleRate <= 0) return false;
        if (lengthMs > 0) durationMs = lengthMs;
        if (anchoredRun == id) return false;
        // A run without audio yet (for example after the end of the stream) is placed later.
        if (framesInRun == 0) return false;
        long heard = framesInRun * 1000L / sampleRate;
        long estimate = positionMs - heard;
        long gap = expectedStartMs - estimate;
        anchorMs = gap >= -600 && gap <= 3000 ? expectedStartMs : UNKNOWN;
        anchoredRun = id;
        return true;
    }

    /** Start of the current run on the song's timeline, or {@link #UNKNOWN}. */
    public long runStartMs() { return anchoredRun == runId ? anchorMs : UNKNOWN; }

    /** Mean level of the last [windowMs] of the current run, in dB, or NaN without data. */
    public float recentDb(int windowMs) { return recentDb(windowMs, 0); }

    /**
     * Mean level of [windowMs] of the current run that ended [agoMs] before the newest step, in
     * dB, or NaN without data.
     */
    public float recentDb(int windowMs, int agoMs) {
        byte[] levels = level;
        int count = Math.min(hops, levels.length);
        int skip = agoMs / HOP_MS, width = Math.max(1, windowMs / HOP_MS);
        int to = count - skip, from = to - width;
        if (from < 0 || to <= from) return Float.NaN;
        return AutomixLevels.meanDb(levels, from, to);
    }

    /**
     * The run's loud reference: the level that 85 % of its non-silent steps stay under, in dB.
     * NaN until the run has 20 seconds of sound.
     */
    public float referenceDb() {
        int total = 0;
        int[] bins;
        synchronized (histogramLock) { bins = histogram.clone(); }
        for (int b : bins) total += b;
        if (total < 2000) return Float.NaN;
        int target = (int) Math.floor((total - 1) * 0.85);
        int seen = 0;
        for (int q = 0; q < bins.length; q++) {
            seen += bins[q];
            if (seen > target) return (float) AutomixLevels.dequantize((byte) q);
        }
        return Float.NaN;
    }

    /** One finished, placed run of measurements. Levels are quantized by {@link AutomixLevels}. */
    public static final class Run {
        public final String track;
        public final long startMs, durationMs;
        public final boolean ended;
        public final byte[] level, low;
        public final int hops;

        public Run(String track, long startMs, long durationMs, boolean ended, byte[] level, byte[] low, int hops) {
            this.track = track;
            this.startMs = startMs;
            this.durationMs = durationMs;
            this.ended = ended;
            this.level = level;
            this.low = low;
            this.hops = hops;
        }

        /** Song time just after the last measured step. */
        public long endMs() { return startMs + (long) hops * HOP_MS; }
    }
}

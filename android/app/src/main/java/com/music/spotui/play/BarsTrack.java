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

package com.music.spotui.play;

final class BarsTrack {
    private static final int CAPACITY = 320;
    private static final long UNSET = Long.MIN_VALUE;
    private static final long PAUSE_SLACK = 20_000_000L;
    private static final long STALE = 150_000_000L;
    private static final long LEAD_IN = 50_000_000L;
    private static final long WINDOW = 2_500_000_000L;
    private static final int CANDIDATES = 256;

    private final long[] content = new long[CAPACITY];
    private final float[][] levels = new float[CAPACITY][BarsDsp.BANDS];
    private final float[] beats = new float[CAPACITY];
    private final long[] candidateWall = new long[CANDIDATES];
    private final long[] candidateValue = new long[CANDIDATES];
    private int head;
    private int size;
    private int candidateHead;
    private int candidateSize;
    private long anchor = UNSET;
    private long lastWall;
    private long lastStart;
    long bufferNanos = 250_000_000L;

    void buffer(long wall, long start) {
        if (lastWall == 0) {
            lastWall = wall;
            lastStart = start;
            return;
        }
        long expected = Math.max(0, start - lastStart);
        long gap = wall - lastWall;
        if (gap > expected + PAUSE_SLACK) {
            for (int i = 0; i < candidateSize; i++) {
                candidateValue[(candidateHead + i) % CANDIDATES] += gap;
            }
            if (anchor != UNSET) {
                anchor += gap;
            }
        }
        lastWall = wall;
        lastStart = start;
        if (gap * 2 < expected) {
            return;
        }
        while (candidateSize > 0 && (candidateSize == CANDIDATES || wall - candidateWall[candidateHead] > WINDOW)) {
            candidateHead = (candidateHead + 1) % CANDIDATES;
            candidateSize--;
        }
        int slot = (candidateHead + candidateSize) % CANDIDATES;
        candidateWall[slot] = wall;
        candidateValue[slot] = wall + bufferNanos - start;
        candidateSize++;
        long best = Long.MAX_VALUE;
        for (int i = 0; i < candidateSize; i++) {
            best = Math.min(best, candidateValue[(candidateHead + i) % CANDIDATES]);
        }
        anchor = best;
    }

    void add(long at, BarsDsp dsp) {
        int slot = (head + size) % CAPACITY;
        if (size == CAPACITY) {
            head = (head + 1) % CAPACITY;
        } else {
            size++;
        }
        content[slot] = at;
        for (int b = 0; b < BarsDsp.BANDS; b++) {
            levels[slot][b] = dsp.level(b);
        }
        beats[slot] = dsp.beat();
    }

    void flush() {
        anchor = UNSET;
        lastWall = 0;
        lastStart = 0;
        size = 0;
        head = 0;
        candidateSize = 0;
        candidateHead = 0;
    }

    float sample(long wall, float[] out) {
        if (anchor == UNSET || size == 0) {
            return -1;
        }
        long at = wall - anchor;
        int first = head;
        int last = (head + size - 1) % CAPACITY;
        if (at > content[last] + STALE || at < content[first] - LEAD_IN) {
            return -1;
        }
        if (at <= content[first]) {
            System.arraycopy(levels[first], 0, out, 0, BarsDsp.BANDS);
            return beats[first];
        }
        if (at >= content[last]) {
            System.arraycopy(levels[last], 0, out, 0, BarsDsp.BANDS);
            return beats[last];
        }
        int low = 0;
        int high = size - 1;
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (content[(head + mid) % CAPACITY] <= at) {
                low = mid;
            } else {
                high = mid;
            }
        }
        int a = (head + low) % CAPACITY;
        int b = (head + high) % CAPACITY;
        long span = content[b] - content[a];
        float t = span <= 0 ? 1f : (float) (at - content[a]) / span;
        for (int i = 0; i < BarsDsp.BANDS; i++) {
            out[i] = levels[a][i] + (levels[b][i] - levels[a][i]) * t;
        }
        return beats[a] + (beats[b] - beats[a]) * t;
    }
}

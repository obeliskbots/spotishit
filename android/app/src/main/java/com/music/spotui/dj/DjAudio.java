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

package com.music.spotui.dj;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for dj audio. */
public final class DjAudio {
    private static final Object LOCK = new Object();
    private static final Map<Object, Source> SOURCES = new WeakHashMap<Object, Source>();
    private static final long DISPLAY_NANOS = 12_000_000L;
    static volatile boolean enabled;
    private static volatile int epoch;

    private DjAudio() {
    }

    static final class Clock {
        private static final long UNSET = Long.MIN_VALUE;
        private static final long PAUSE_SLACK = 20_000_000L;
        private static final long WINDOW = 2_500_000_000L;
        private static final int CANDIDATES = 256;
        private final long[] candidateWall = new long[CANDIDATES];
        private final long[] candidateValue = new long[CANDIDATES];
        private int candidateHead;
        private int candidateSize;
        long anchor = UNSET;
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

        void flush() {
            anchor = UNSET;
            lastWall = 0;
            lastStart = 0;
            candidateSize = 0;
            candidateHead = 0;
        }
    }

    static final class Source {
        DjBeat beat;
        final Clock clock = new Clock();
        int rate;
        int channels;
        int encoding;
        int bytes;
        long total;
        long lastFeed;
        int epoch = -1;
        float[] mono = new float[4096];
    }

    static long outputLatency() {
        return com.music.spotui.play.PlayingBars.outputLatency();
    }

    static void setEnabled(boolean on) {
        if (on && !enabled) {
            epoch++;
        }
        enabled = on;
        try {
            com.music.spotui.di.SongPlayer.INSTANCE.refreshAudioOffload();
        } catch (Throwable ignored) {
        }
    }

    /** Returns true while AI DJ beat analysis is actively consuming PCM audio buffers. */
    public static boolean isEnabled() {
        return enabled;
    }

    public static void configure(Object key, int rate, int channels, int encoding) {
        try {
            int bytes = encoding == 2 ? 2 : (encoding == 21 ? 3 : (encoding == 4 || encoding == 22 ? 4 : 0));
            synchronized (LOCK) {
                Source s = SOURCES.get(key);
                if (s == null) {
                    s = new Source();
                    SOURCES.put(key, s);
                }
                s.rate = bytes == 0 || channels <= 0 ? 0 : rate;
                s.channels = channels;
                s.encoding = encoding;
                s.bytes = bytes;
                s.total = 0;
                s.epoch = -1;
                s.clock.flush();
                if (s.rate > 0) {
                    s.clock.bufferNanos = com.music.spotui.play.PlayingBars.trackBuffer(rate, channels);
                }
                // Defer allocating DjBeat's FFT and spectral history buffers until DJ mode is
                // actually active and receiving audio.
                s.beat = null;
            }
        } catch (Throwable ignored) {
        }
    }

    public static void flush(Object key) {
        try {
            synchronized (LOCK) {
                Source s = SOURCES.get(key);
                if (s != null) {
                    s.total = 0;
                    s.clock.flush();
                    if (s.beat != null) {
                        s.beat.reset();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void release(Object key) {
        synchronized (LOCK) {
            SOURCES.remove(key);
        }
    }

    public static void feed(Object key, ByteBuffer input) {
        if (!enabled || input == null) {
            return;
        }
        try {
            Source s;
            synchronized (LOCK) {
                s = SOURCES.get(key);
            }
            if (s == null || s.rate <= 0) {
                return;
            }
            if (s.beat == null) {
                s.beat = new DjBeat(s.rate);
            }
            if (s.epoch != epoch) {
                s.epoch = epoch;
                s.total = 0;
                s.clock.flush();
                s.beat.reset();
            }
            int frameBytes = s.bytes * s.channels;
            int frames = input.remaining() / frameBytes;
            if (frames <= 0) {
                return;
            }
            long wall = System.nanoTime();
            long start = s.total * 1_000_000_000L / s.rate;
            synchronized (s) {
                s.clock.buffer(wall, start);
            }
            if (s.mono.length < frames) {
                s.mono = new float[frames];
            }
            ByteBuffer buffer = input.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int base = buffer.position();
            int channels = s.channels;
            for (int i = 0; i < frames; i++) {
                float sum = 0;
                int at = base + i * frameBytes;
                for (int c = 0; c < channels; c++) {
                    sum += sample(buffer, at + c * s.bytes, s.encoding);
                }
                s.mono[i] = sum / channels;
            }
            s.beat.push(s.mono, frames);
            s.total += frames;
            s.lastFeed = wall;
        } catch (Throwable ignored) {
        }
    }

    private static float sample(ByteBuffer b, int at, int encoding) {
        switch (encoding) {
            case 2:
                return b.getShort(at) / 32768f;
            case 21: {
                int v = (b.get(at) & 0xff) | ((b.get(at + 1) & 0xff) << 8) | (b.get(at + 2) << 16);
                return v / 8388608f;
            }
            case 22:
                return b.getInt(at) / 2147483648f;
            case 4:
                return b.getFloat(at);
            default:
                return 0;
        }
    }

    static final class View {
        DjBeat beat;
        long now;
        boolean fresh;
    }

    static boolean view(View out) {
        out.beat = null;
        out.fresh = false;
        if (!enabled) {
            return false;
        }
        long wall = System.nanoTime();
        Source best = null;
        synchronized (LOCK) {
            for (Source s : SOURCES.values()) {
                if (s.beat != null && s.epoch == epoch && wall - s.lastFeed < 1_500_000_000L && (best == null || s.lastFeed > best.lastFeed)) {
                    best = s;
                }
            }
        }
        if (best == null) {
            return false;
        }
        long anchor;
        synchronized (best) {
            anchor = best.clock.anchor;
        }
        if (anchor == Clock.UNSET) {
            return false;
        }
        out.beat = best.beat;
        out.now = wall + DISPLAY_NANOS - outputLatency() - anchor;
        out.fresh = true;
        return true;
    }
}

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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Measures one stream of PCM for moving bars: five frequency bands and a beat, each kept with the
 * time at which it is heard. The audio thread calls {@link #configure}, {@link #feed} and
 * {@link #flush}; the main thread reads the levels of a moment with {@link #sample}.
 */
public final class BarsSource {
    /** The number of levels {@link #sample} writes. */
    public static final int BANDS = BarsDsp.BANDS;

    private static final long ACTIVE_NANOS = 1_500_000_000L;
    private final BarsDsp dsp = new BarsDsp();
    private final BarsTrack track = new BarsTrack();
    private int rate;
    private int channels;
    private int encoding;
    private int bytes;
    private long total;
    private boolean analyzing;
    private volatile long lastActive;

    /** Prepares for PCM of this form. An unknown {@code encoding} turns the measuring off. */
    public void configure(int rate, int channels, int encoding) {
        bytes = encoding == 2 ? 2 : (encoding == 21 ? 3 : (encoding == 4 || encoding == 22 ? 4 : 0));
        this.rate = bytes == 0 || channels <= 0 ? 0 : rate;
        this.channels = channels;
        this.encoding = encoding;
        total = 0;
        analyzing = false;
        synchronized (track) {
            track.flush();
            track.bufferNanos = PlayingBars.trackBuffer(rate, channels);
        }
        if (this.rate > 0) {
            dsp.configure(rate);
        }
    }

    /** True when the PCM is of a form that can be measured. */
    public boolean usable() {
        return rate > 0;
    }

    /** True when sound was measured a moment ago. */
    public boolean active() {
        return lastActive != 0 && System.nanoTime() - lastActive < ACTIVE_NANOS;
    }

    /** Forgets what was measured, as after a jump to another position. */
    public void flush() {
        rest();
        dsp.restart();
    }

    /** Stops measuring until the next {@link #feed}. */
    public void rest() {
        total = 0;
        analyzing = false;
        synchronized (track) {
            track.flush();
        }
    }

    /** Whether the last buffer was measured. */
    boolean analyzing() {
        return analyzing;
    }

    /** Measures {@code input} without changing its position. */
    public void feed(ByteBuffer input) {
        if (rate <= 0) {
            return;
        }
        int frames = input.remaining() / (bytes * channels);
        if (frames <= 0) {
            return;
        }
        if (!analyzing) {
            flush();
        }
        long wall = System.nanoTime();
        synchronized (track) {
            track.buffer(wall, total * 1_000_000_000L / rate);
        }
        ByteBuffer buffer = input.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        long half = dsp.hopNanos() / 2;
        for (int i = 0; i < frames; i++) {
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                sum += read(buffer, encoding);
            }
            if (dsp.push(sum / channels)) {
                long at = (total + i + 1) * 1_000_000_000L / rate - half;
                synchronized (track) {
                    track.add(at, dsp);
                }
            }
        }
        analyzing = true;
        total += frames;
        lastActive = wall;
    }

    /**
     * Writes the levels heard at {@code wall} (System.nanoTime) to {@code out} and returns the
     * beat, or returns -1 when nothing was measured for that moment.
     */
    public float sample(long wall, float[] out) {
        synchronized (track) {
            return track.sample(wall, out);
        }
    }

    private static float read(ByteBuffer buffer, int encoding) {
        switch (encoding) {
            case 2:
                return buffer.getShort() / 32768f;
            case 4:
                float f = buffer.getFloat();
                return f != f ? 0f : Math.max(-1f, Math.min(1f, f));
            case 21:
                int lo = buffer.get() & 0xff;
                int mid = buffer.get() & 0xff;
                int hi = buffer.get();
                return ((hi << 16) | (mid << 8) | lo) / 8388608f;
            case 22:
                return buffer.getInt() / 2147483648f;
            default:
                return 0f;
        }
    }
}

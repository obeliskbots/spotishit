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

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for playing bars. */
public final class PlayingBars {
    private static final Object LOCK = new Object();
    private static final Map<Object, Source> SOURCES = new WeakHashMap<Object, Source>();
    private static final float[] RESTING = {0.1f, 0.22f, 0.13f, 0.19f, 0.09f};
    private static final long DISPLAY_NANOS = 12_000_000L;
    private static final long ACTIVE_NANOS = 1_500_000_000L;
    private static final long OBSERVER_ACTIVE_NANOS = 2_000_000_000L;
    private static volatile long lastObservedNanos;
    private static long latencyNanos = 45_000_000L;
    private static long latencyAt;
    private static Method latencyMethod;

    private static final class Source {
        final BarsDsp dsp = new BarsDsp();
        final BarsTrack track = new BarsTrack();
        int rate;
        int channels;
        int encoding;
        int bytes;
        float gain;
        long total;
        long lastActive;
        boolean analyzing;
    }

    private PlayingBars() {
    }

    public static void configure(Object key, int rate, int channels, int encoding, float gain) {
        com.music.spotui.dj.DjAudio.configure(key, rate, channels, encoding);
        try {
            int bytes = encoding == 2 ? 2 : (encoding == 21 ? 3 : (encoding == 4 || encoding == 22 ? 4 : 0));
            synchronized (LOCK) {
                Source source = SOURCES.get(key);
                if (source == null) {
                    source = new Source();
                    SOURCES.put(key, source);
                }
                source.rate = bytes == 0 || channels <= 0 ? 0 : rate;
                source.channels = channels;
                source.encoding = encoding;
                source.bytes = bytes;
                source.gain = gain;
                source.total = 0;
                source.analyzing = false;
                source.track.flush();
                source.track.bufferNanos = trackBuffer(rate, channels);
                if (source.rate > 0) {
                    source.dsp.configure(rate);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void gain(Object key, float gain) {
        synchronized (LOCK) {
            Source source = SOURCES.get(key);
            if (source != null) {
                source.gain = gain;
            }
        }
    }

    public static void flush(Object key) {
        com.music.spotui.dj.DjAudio.flush(key);
        try {
            synchronized (LOCK) {
                Source source = SOURCES.get(key);
                if (source != null) {
                    source.total = 0;
                    source.analyzing = false;
                    source.track.flush();
                    source.dsp.restart();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void release(Object key) {
        com.music.spotui.dj.DjAudio.release(key);
        synchronized (LOCK) {
            SOURCES.remove(key);
        }
    }

    /**
     * Returns true when a UI component read playing-bar levels within the observation window.
     */
    public static boolean isActiveObserver() {
        long observed = lastObservedNanos;
        return observed != 0L && System.nanoTime() - observed <= OBSERVER_ACTIVE_NANOS;
    }

    public static void feed(Object key, ByteBuffer input, boolean analyze) {
        com.music.spotui.dj.DjAudio.feed(key, input);
        try {
            Source source;
            synchronized (LOCK) {
                source = SOURCES.get(key);
            }
            if (source == null || source.rate <= 0) {
                return;
            }
            if (!analyze || !isActiveObserver()) {
                if (source.analyzing) {
                    source.analyzing = false;
                    source.total = 0;
                    synchronized (LOCK) {
                        source.track.flush();
                    }
                }
                return;
            }
            int frameBytes = source.bytes * source.channels;
            int frames = input.remaining() / frameBytes;
            if (frames <= 0) {
                return;
            }
            if (!source.analyzing) {
                source.total = 0;
                synchronized (LOCK) {
                    source.track.flush();
                }
                source.dsp.restart();
            }
            long wall = System.nanoTime();
            long start = source.total * 1_000_000_000L / source.rate;
            synchronized (LOCK) {
                source.track.buffer(wall, start);
            }
            ByteBuffer buffer = input.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            long half = source.dsp.hopNanos() / 2;
            int channels = source.channels;
            for (int i = 0; i < frames; i++) {
                float sum = 0;
                for (int c = 0; c < channels; c++) {
                    sum += read(buffer, source.encoding);
                }
                if (source.dsp.push(sum / channels)) {
                    long at = (source.total + i + 1) * 1_000_000_000L / source.rate - half;
                    synchronized (LOCK) {
                        source.track.add(at, source.dsp);
                    }
                }
            }
            source.analyzing = true;
            source.total += frames;
            source.lastActive = wall;
        } catch (Throwable ignored) {
        }
    }

    public static PlaybackVisualizerFrame frame(long frameNanos) {
        lastObservedNanos = System.nanoTime();
        try {
            long query = frameNanos + DISPLAY_NANOS - outputLatency();
            long now = System.nanoTime();
            float[] mix = new float[BarsDsp.BANDS];
            float[] sample = new float[BarsDsp.BANDS];
            float beat = 0;
            boolean fresh = false;
            boolean active = false;
            synchronized (LOCK) {
                for (Source source : SOURCES.values()) {
                    if (source.gain <= 0.001f || source.rate <= 0) {
                        continue;
                    }
                    if (now - source.lastActive < ACTIVE_NANOS) {
                        active = true;
                    }
                    float value = source.track.sample(query, sample);
                    if (value < 0) {
                        continue;
                    }
                    fresh = true;
                    for (int b = 0; b < BarsDsp.BANDS; b++) {
                        float v = sample[b] * source.gain;
                        mix[b] += v * v;
                    }
                    beat = Math.max(beat, value * source.gain);
                }
            }
            if (!fresh) {
                if (!active) {
                    return null;
                }
                return new PlaybackVisualizerFrame(RESTING[0], RESTING[1], RESTING[2], RESTING[3], RESTING[4], 0f, frameNanos);
            }
            for (int b = 0; b < BarsDsp.BANDS; b++) {
                mix[b] = Math.min(1f, (float) Math.sqrt(mix[b]));
            }
            return new PlaybackVisualizerFrame(mix[0], mix[1], mix[2], mix[3], mix[4], Math.min(1f, beat), frameNanos);
        } catch (Throwable error) {
            return null;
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

    public static long trackBuffer(int rate, int channels) {
        long fallback = 250_000_000L;
        try {
            if (rate <= 0 || channels <= 0) {
                return fallback;
            }
            int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int minimum = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) {
                return fallback;
            }
            long frameBytes = 2L * channels;
            long nanos = minimum * 4L * 1_000_000_000L / (frameBytes * rate);
            return Math.max(250_000_000L, Math.min(750_000_000L, nanos));
        } catch (Throwable error) {
            return fallback;
        }
    }

    public static long outputLatency() {
        long now = System.nanoTime();
        if (latencyAt != 0 && now - latencyAt < 3_000_000_000L) {
            return latencyNanos;
        }
        latencyAt = now;
        int ms = -1;
        AudioManager manager = null;
        try {
            Context context = Refl.app();
            manager = context == null ? null : (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager != null) {
                if (latencyMethod == null) {
                    latencyMethod = AudioManager.class.getMethod("getOutputLatency", int.class);
                }
                ms = (Integer) latencyMethod.invoke(manager, AudioManager.STREAM_MUSIC);
            }
        } catch (Throwable ignored) {
        }
        if (ms <= 0 || ms > 800) {
            ms = 45 + (bluetooth(manager) ? 170 : 0);
        }
        latencyNanos = ms * 1_000_000L;
        return latencyNanos;
    }

    private static boolean bluetooth(AudioManager manager) {
        try {
            if (manager == null) {
                return false;
            }
            for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int type = device.getType();
                if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == 26 || type == 27) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}

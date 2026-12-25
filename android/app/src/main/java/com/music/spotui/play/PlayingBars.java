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

import com.music.spotui.AppContext;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for playing bars. */
public final class PlayingBars {
    private static final Object LOCK = new Object();
    private static final Map<Object, Source> SOURCES = new WeakHashMap<Object, Source>();
    private static final float[] RESTING = {0.1f, 0.22f, 0.13f, 0.19f, 0.09f};
    private static final long DISPLAY_NANOS = 12_000_000L;
    private static final long OBSERVER_ACTIVE_NANOS = 2_000_000_000L;
    private static volatile long lastObservedNanos;
    private static long latencyNanos = 45_000_000L;
    private static long latencyAt;
    private static Method latencyMethod;

    /** One playback chain's measurements with the volume it is mixed at. */
    private static final class Source {
        final BarsSource bars = new BarsSource();
        volatile float gain;
    }

    private PlayingBars() {
    }

    public static void configure(Object key, int rate, int channels, int encoding, float gain) {
        try {
            synchronized (LOCK) {
                Source source = SOURCES.get(key);
                if (source == null) {
                    source = new Source();
                    SOURCES.put(key, source);
                }
                source.gain = gain;
                source.bars.configure(rate, channels, encoding);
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
        try {
            synchronized (LOCK) {
                Source source = SOURCES.get(key);
                if (source != null) {
                    source.bars.flush();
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

    /**
     * Returns true when a UI component read playing-bar levels within the observation window.
     */
    public static boolean isActiveObserver() {
        long observed = lastObservedNanos;
        return observed != 0L && System.nanoTime() - observed <= OBSERVER_ACTIVE_NANOS;
    }

    public static void feed(Object key, ByteBuffer input, boolean analyze) {
        try {
            Source source;
            synchronized (LOCK) {
                source = SOURCES.get(key);
            }
            if (source == null || !source.bars.usable()) {
                return;
            }
            if (!analyze || !isActiveObserver()) {
                if (source.bars.analyzing()) {
                    source.bars.rest();
                }
                return;
            }
            source.bars.feed(input);
        } catch (Throwable ignored) {
        }
    }

    /** The moment of the sound that is heard while the frame of {@code frameNanos} is shown. */
    public static long heardAt(long frameNanos) {
        return frameNanos + DISPLAY_NANOS - outputLatency();
    }

    public static PlaybackVisualizerFrame frame(long frameNanos) {
        lastObservedNanos = System.nanoTime();
        try {
            long query = heardAt(frameNanos);
            float[] mix = new float[BarsDsp.BANDS];
            float[] sample = new float[BarsDsp.BANDS];
            float beat = 0;
            boolean fresh = false;
            boolean active = false;
            synchronized (LOCK) {
                for (Source source : SOURCES.values()) {
                    if (source.gain <= 0.001f || !source.bars.usable()) {
                        continue;
                    }
                    if (source.bars.active()) {
                        active = true;
                    }
                    float value = source.bars.sample(query, sample);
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
            Context context = AppContext.get();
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

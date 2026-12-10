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

package com.music.spotui.audio;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import kotlinx.coroutines.flow.FlowKt;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlow;
import kotlinx.coroutines.flow.StateFlowKt;

/** Mixes frequency and beat measurements from active audio sources. */
public final class PlaybackVisualizer {
    private static final long SOURCE_STALE_NANOS = 250_000_000L;
    private static final long OBSERVER_ACTIVE_NANOS = 2_000_000_000L;
    private static final PlaybackVisualizerFrame EMPTY_FRAME = new PlaybackVisualizerFrame();
    public static final PlaybackVisualizer INSTANCE = new PlaybackVisualizer();

    private final Map<Long, Source> sources = new LinkedHashMap<>();
    private final MutableStateFlow<PlaybackVisualizerFrame> mutableFrames = StateFlowKt.MutableStateFlow(EMPTY_FRAME);
    private final StateFlow<PlaybackVisualizerFrame> frames = FlowKt.asStateFlow(mutableFrames);
    private final float[] mixEnergy = new float[5];
    private long nextSourceId = 1;
    private volatile long lastObservedNanos;

    private PlaybackVisualizer() { }

    public StateFlow<PlaybackVisualizerFrame> getFrames() {
        lastObservedNanos = System.nanoTime();
        return frames;
    }

    /**
     * Returns true when a Flow collector is subscribed or a polling consumer (such as the lyrics
     * view or backdrop) read the current frame within the observation window.
     */
    public boolean isActiveObserver() {
        if (mutableFrames.getSubscriptionCount().getValue() > 0) {
            return true;
        }
        long observed = lastObservedNanos;
        return observed != 0L && System.nanoTime() - observed <= OBSERVER_ACTIVE_NANOS;
    }

    public synchronized long registerSource(float initialGain) {
        long id = nextSourceId++;
        sources.put(id, new Source(clamp(initialGain)));
        return id;
    }

    public synchronized void setSourceGain(long sourceId, float gain) {
        Source source = sources.get(sourceId);
        if (source != null) source.gain = clamp(gain);
    }

    public synchronized void publish(long sourceId, float[] levels, float beat, long capturedAtNanos) {
        Source source = sources.get(sourceId);
        if (source == null) return;
        for (int band = 0; band < source.levels.length; band++) {
            source.levels[band] = band < levels.length ? clamp(levels[band]) : 0f;
        }
        source.beat = clamp(beat);
        source.capturedAtNanos = capturedAtNanos;
        emitMixedFrame(capturedAtNanos);
    }

    public synchronized void clearSource(long sourceId) {
        Source source = sources.get(sourceId);
        if (source == null) return;
        Arrays.fill(source.levels, 0f);
        source.beat = 0f;
        source.capturedAtNanos = 0L;
    }

    public synchronized void unregisterSource(long sourceId) {
        sources.remove(sourceId);
        if (sources.isEmpty()) mutableFrames.setValue(EMPTY_FRAME);
    }

    private void emitMixedFrame(long nowNanos) {
        Arrays.fill(mixEnergy, 0f);
        float beat = 0f;
        long capturedAt = 0;
        for (Source source : sources.values()) {
            if (source.capturedAtNanos == 0 || nowNanos - source.capturedAtNanos > SOURCE_STALE_NANOS
                    || !(source.gain > 0.001f)) continue;
            for (int band = 0; band < mixEnergy.length; band++) {
                float weightedLevel = source.levels[band] * source.gain;
                mixEnergy[band] += weightedLevel * weightedLevel;
            }
            beat = Math.max(beat, source.beat * source.gain);
            capturedAt = Math.max(capturedAt, source.capturedAtNanos);
        }
        for (int band = 0; band < mixEnergy.length; band++) {
            mixEnergy[band] = clamp((float) Math.sqrt(mixEnergy[band]));
        }
        mutableFrames.setValue(new PlaybackVisualizerFrame(
                mixEnergy[0], mixEnergy[1], mixEnergy[2], mixEnergy[3], mixEnergy[4], clamp(beat), capturedAt));
    }

    private static float clamp(float value) { return value < 0f ? 0f : value > 1f ? 1f : value; }

    private static final class Source {
        final float[] levels = new float[5];
        float gain;
        float beat;
        long capturedAtNanos;

        Source(float gain) { this.gain = gain; }
    }
}

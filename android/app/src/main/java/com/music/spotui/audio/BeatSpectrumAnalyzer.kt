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

package com.music.spotui.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns a mono PCM stream into five smoothed band levels and a beat envelope.
 *
 * Samples pass through four one-pole low-pass filters with cut-offs at 120, 360, 1150 and 3600 Hz.
 * The differences between adjacent filter outputs give five band signals. Every frame of about 22 ms
 * (at least 128 samples) yields an RMS level per band, normalised by a slowly decaying peak. A beat
 * is reported when the bass-weighted flux rises above a threshold, at least six frames after the
 * previous beat.
 *
 * Call [configure] before pushing samples. The analyzer is not thread-safe.
 */
class BeatSpectrumAnalyzer {
    private val bandCount = 5
    private val initialLevel = 0.015f
    private val minSampleRate = 8_000
    private val minFrameSize = 128
    private val frameSeconds = 0.022f
    private val twoPi = 6.283185307179586
    private val minPeak = 0.006f
    private val peakDecay = 0.988f
    private val peakHeadroom = 1.05f
    private val riseRate = 0.72f
    private val fallRate = 0.19f
    private val bassWeight = 0.72f
    private val midWeight = 0.28f
    private val bassAverageRate = 0.055f
    private val fluxEpsilon = 0.008f
    private val beatThreshold = 0.48f
    private val minBassLevel = 0.018f
    private val minFramesBetweenBeats = 6
    private val beatDecay = 0.63f

    private val cutoffs = floatArrayOf(120f, 360f, 1150f, 3600f)
    private val alphas = FloatArray(cutoffs.size)
    private val lowPass = FloatArray(cutoffs.size)
    private val energy = FloatArray(bandCount)
    private val peaks = FloatArray(bandCount) { initialLevel }
    private val smoothed = FloatArray(bandCount)
    private val rms = FloatArray(bandCount)
    private var sampleRate = 48_000
    private var frameSize = 1_000
    private var samplesInFrame = 0
    private var bassAverage = initialLevel
    private var beatEnvelope = 0f
    private var framesSinceBeat = 10

    /**
     * Sets the sample rate in hertz (at least 8000) and resets the analyzer. The frame length is
     * 22 ms of samples, and at least 128.
     */
    fun configure(newSampleRate: Int) {
        sampleRate = max(newSampleRate, minSampleRate)
        frameSize = max((sampleRate * frameSeconds).toInt(), minFrameSize)
        for (i in cutoffs.indices) {
            alphas[i] = 1f - exp(cutoffs[i].toDouble() * -twoPi / sampleRate).toFloat()
        }
        reset()
    }

    /**
     * Adds one sample in the range `[-1, 1]` (values outside it are clamped; infinite values count
     * as silence). Returns a frame when this sample completes one, and null otherwise.
     */
    fun push(sample: Float): BeatSpectrumFrame? {
        val input = if (abs(sample) > Float.MAX_VALUE) 0f else sample.coerceIn(-1f, 1f)
        for (i in lowPass.indices) {
            lowPass[i] += alphas[i] * (input - lowPass[i])
        }
        val f0 = lowPass[0]
        val f1 = lowPass[1]
        val f2 = lowPass[2]
        val f3 = lowPass[3]
        val d0 = f0
        val d1 = f1 - f0
        val d2 = f2 - f1
        val d3 = f3 - f2
        val d4 = input - f3
        energy[0] += d0 * d0
        energy[1] += d1 * d1
        energy[2] += d2 * d2
        energy[3] += d3 * d3
        energy[4] += d4 * d4

        samplesInFrame += 1
        if (samplesInFrame < frameSize) return null

        val bandCount = rms.size
        for (band in 0 until bandCount) {
            val level = sqrt(energy[band] / samplesInFrame)
            rms[band] = level
            peaks[band] = max(max(level, peaks[band] * peakDecay), minPeak)
            val normalised = sqrt((rms[band] / (peaks[band] * peakHeadroom)).coerceIn(0f, 1f))
            val previous = smoothed[band]
            val rate = if (normalised <= previous) fallRate else riseRate
            smoothed[band] = previous + (normalised - previous) * rate
            energy[band] = 0f
        }

        val bassLevel = rms[0] * bassWeight + rms[1] * midWeight
        val average = bassAverage + (bassLevel - bassAverage) * bassAverageRate
        bassAverage = average
        val flux = ((bassLevel - average) / (average + fluxEpsilon)).coerceAtLeast(0f)
        framesSinceBeat += 1
        var envelope = beatDecay * beatEnvelope
        if (flux > beatThreshold && bassLevel > minBassLevel && framesSinceBeat >= minFramesBetweenBeats) {
            framesSinceBeat = 0
            envelope = 1f
        }
        beatEnvelope = envelope
        samplesInFrame = 0
        return BeatSpectrumFrame(smoothed.copyOf(), beatEnvelope)
    }

    /** Clears the filters, the energy accumulators and the beat state. The configured rate is kept. */
    fun reset() {
        lowPass.fill(0f)
        energy.fill(0f)
        peaks.fill(initialLevel)
        smoothed.fill(0f)
        samplesInFrame = 0
        bassAverage = initialLevel
        beatEnvelope = 0f
        framesSinceBeat = 10
    }
}

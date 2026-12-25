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

package com.music.spotui.automix

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A song's estimated tempo and how clearly the measured levels showed it (0 to 1). */
data class AutomixTempoEstimate(val bpm: Double, val confidence: Double)

/**
 * Tempo and beat estimates from the 10 ms levels the Automix meter records.
 *
 * Onsets are taken as rises in the low end and in the whole signal. The tempo is the strongest
 * repetition of those rises between [MIN_BPM] and [MAX_BPM], with a mild preference for tempos
 * near 120 BPM, and the beat position is the offset on that grid that collects the most onset
 * strength. This is a light estimate for planning transitions, not a full beat tracker.
 */
object AutomixTempo {
    const val MIN_BPM = 60.0
    const val MAX_BPM = 180.0
    private const val HOPS_PER_MINUTE = 60_000.0 / AutomixMeter.HOP_MS

    /** Onset strength of each step in [from] until [to]. */
    fun novelty(level: ByteArray, low: ByteArray, from: Int, to: Int): DoubleArray {
        val start = from.coerceAtLeast(1)
        val end = minOf(to, level.size, low.size)
        if (end <= start) return DoubleArray(0)
        val raw = DoubleArray(end - start)
        for (i in start until end) {
            val full = AutomixLevels.dequantize(level[i]) - AutomixLevels.dequantize(level[i - 1])
            val bass = AutomixLevels.dequantize(low[i]) - AutomixLevels.dequantize(low[i - 1])
            raw[i - start] = bass.coerceAtLeast(0.0) + 0.5 * full.coerceAtLeast(0.0)
        }
        // Remove the slowly changing part so steady passages do not count as onsets.
        val window = 25
        val prefix = DoubleArray(raw.size + 1)
        for (i in raw.indices) prefix[i + 1] = prefix[i] + raw[i]
        return DoubleArray(raw.size) { i ->
            val a = (i - window).coerceAtLeast(0)
            val b = (i + window + 1).coerceAtMost(raw.size)
            (raw[i] - (prefix[b] - prefix[a]) / (b - a)).coerceAtLeast(0.0)
        }
    }

    /** Estimates the tempo of steps [from] until [to], or null when the range is too short. */
    fun estimate(level: ByteArray, low: ByteArray, from: Int, to: Int): AutomixTempoEstimate? {
        val onset = novelty(level, low, from, to)
        if (onset.size < 1000) return null
        val minLag = (HOPS_PER_MINUTE / MAX_BPM).toInt()
        val maxLag = (HOPS_PER_MINUTE / MIN_BPM).toInt() + 1
        if (onset.size <= maxLag * 4) return null
        val corr = DoubleArray(maxLag + 2)
        for (lag in minLag - 1..maxLag + 1) {
            var sum = 0.0
            val n = onset.size - lag
            for (i in 0 until n) sum += onset[i] * onset[i + lag]
            corr[lag] = sum / n
        }
        var best = -1
        var bestScore = 0.0
        for (lag in minLag..maxLag) {
            if (corr[lag] < corr[lag - 1] || corr[lag] < corr[lag + 1]) continue
            val bpm = HOPS_PER_MINUTE / lag
            val octaves = ln(bpm / 120.0) / ln(2.0)
            val score = corr[lag] * exp(-0.5 * octaves * octaves)
            if (score > bestScore) {
                bestScore = score
                best = lag
            }
        }
        if (best < 0) return null
        val a = corr[best - 1]
        val b = corr[best]
        val c = corr[best + 1]
        val denominator = a - 2 * b + c
        val shift = if (denominator != 0.0) (0.5 * (a - c) / denominator).coerceIn(-0.5, 0.5) else 0.0
        val lag = best + shift
        var mean = 0.0
        for (l in minLag..maxLag) mean += corr[l]
        mean /= (maxLag - minLag + 1)
        var variance = 0.0
        for (l in minLag..maxLag) variance += (corr[l] - mean) * (corr[l] - mean)
        val deviation = sqrt(variance / (maxLag - minLag + 1))
        if (deviation <= 0) return null
        val z = (b - mean) / deviation
        val confidence = ((z - 2.5) / 2.5).coerceIn(0.0, 1.0)
        return AutomixTempoEstimate(HOPS_PER_MINUTE / lag, confidence)
    }

    /**
     * Returns the step, counted from [from], of the beat grid with [bpm] that collects the most
     * onset strength in [from] until [to], or -1 when the range is too short.
     */
    fun phase(level: ByteArray, low: ByteArray, from: Int, to: Int, bpm: Double): Int {
        if (bpm <= 0) return -1
        val onset = novelty(level, low, from, to)
        val period = HOPS_PER_MINUTE / bpm
        if (onset.size < period * 4) return -1
        var bestPhase = -1
        var bestScore = -1.0
        val steps = period.toInt().coerceAtLeast(1)
        for (offset in 0 until steps) {
            var score = 0.0
            var position = offset.toDouble()
            while (position < onset.size) {
                val i = position.roundToInt()
                if (i < onset.size) {
                    // A beat may land a step early or late on a coarse grid.
                    score += onset[i] + 0.5 * ((if (i > 0) onset[i - 1] else 0.0) + (if (i + 1 < onset.size) onset[i + 1] else 0.0))
                }
                position += period
            }
            if (score > bestScore) {
                bestScore = score
                bestPhase = offset
            }
        }
        // novelty() starts one step after [from] because it compares each step with the one before.
        return if (bestPhase < 0) -1 else bestPhase + (if (from < 1) 1 - from else 0)
    }

    /**
     * Folds [incomingBpm] by octaves until it lies within 0.67 to 1.5 times [outgoingBpm], so a
     * song at half or double tempo is compared on the same beat. Adapted from BitChord's
     * transition policy (alignTempoOctave).
     */
    fun alignTempoOctave(outgoingBpm: Double, incomingBpm: Double): Double {
        if (outgoingBpm <= 0 || incomingBpm <= 0) return incomingBpm
        var aligned = incomingBpm
        while (aligned / outgoingBpm > 1.5) aligned /= 2
        while (aligned / outgoingBpm < 0.67) aligned *= 2
        return aligned
    }
}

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

import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Level arithmetic shared by the Automix meter, the stored song shapes and the planner.
 *
 * Levels are mean-square values in dB relative to full scale, stored as one unsigned byte in
 * half-dB steps from -100 dB (byte 0, also used for silence) to +27.5 dB.
 */
object AutomixLevels {
    /** Level used for silence. */
    const val FLOOR_DB = -100.0

    @JvmStatic
    fun quantize(db: Double): Byte {
        if (db.isNaN()) return 0
        return ((db - FLOOR_DB) * 2).roundToInt().coerceIn(0, 255).toByte()
    }

    @JvmStatic
    fun dequantize(q: Byte): Double = (q.toInt() and 0xff) / 2.0 + FLOOR_DB

    /** Energy of one stored level. */
    @JvmStatic
    fun energy(q: Byte): Double = if (q.toInt() == 0) 0.0 else 10.0.pow(dequantize(q) / 10)

    /** Converts an energy back to dB; silence gives [FLOOR_DB]. */
    @JvmStatic
    fun db(energy: Double): Double = if (energy <= 0) FLOOR_DB else (10 * log10(energy)).coerceAtLeast(FLOOR_DB)

    /** Mean level of steps [from] until [to] (exclusive), averaged as energy, in dB. */
    @JvmStatic
    fun meanDb(levels: ByteArray, from: Int, to: Int): Float {
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(levels.size)
        if (end <= start) return Float.NaN
        var sum = 0.0
        for (i in start until end) sum += energy(levels[i])
        return db(sum / (end - start)).toFloat()
    }

    /**
     * The level that [fraction] of the non-silent steps in [from] until [to] stay under, in dB.
     * Automix uses the 85th percentile as a song's loud reference, as BitChord's transition policy
     * does. Returns NaN when the range holds no sound.
     */
    @JvmStatic
    fun percentileDb(levels: ByteArray, from: Int = 0, to: Int = levels.size, fraction: Double = 0.85): Float {
        val bins = IntArray(256)
        var total = 0
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(levels.size)) {
            val q = levels[i].toInt() and 0xff
            if (q != 0) {
                bins[q]++
                total++
            }
        }
        if (total == 0) return Float.NaN
        val target = floor((total - 1) * fraction).toInt()
        var seen = 0
        for (q in bins.indices) {
            seen += bins[q]
            if (seen > target) return dequantize(q.toByte()).toFloat()
        }
        return Float.NaN
    }

    /**
     * Averages groups of [factor] steps as energy, which turns 10 ms steps into coarser ones for
     * storage.
     */
    @JvmStatic
    fun downsample(levels: ByteArray, from: Int, to: Int, factor: Int): ByteArray {
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(levels.size)
        if (end <= start || factor < 1) return ByteArray(0)
        val out = ByteArray((end - start + factor - 1) / factor)
        for (o in out.indices) {
            val a = start + o * factor
            val b = minOf(end, a + factor)
            var sum = 0.0
            for (i in a until b) sum += energy(levels[i])
            out[o] = quantize(db(sum / (b - a)))
        }
        return out
    }

    /**
     * Smooths [levels] with a centred moving average of [width] steps, in energy, and returns dB
     * values.
     */
    @JvmStatic
    fun smoothDb(levels: ByteArray, width: Int): DoubleArray {
        val n = levels.size
        val out = DoubleArray(n)
        if (n == 0) return out
        val e = DoubleArray(n) { energy(levels[it]) }
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + e[i]
        val half = (width.coerceAtLeast(1)) / 2
        for (i in 0 until n) {
            val a = (i - half).coerceAtLeast(0)
            val b = (i + half + 1).coerceAtMost(n)
            out[i] = db((prefix[b] - prefix[a]) / (b - a))
        }
        return out
    }
}

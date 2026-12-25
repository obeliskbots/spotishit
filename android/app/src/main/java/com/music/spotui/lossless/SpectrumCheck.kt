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

package com.music.spotui.lossless

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Measures decoded audio for the lossless check.
 *
 * Lossy encoders (MP3, AAC, Vorbis, Opus) remove high frequencies with a steep low-pass filter,
 * at about 16 kHz for 128 kbps MP3 and about 20 kHz for 320 kbps. Decoding such a file and storing
 * it as FLAC keeps that cut: the spectrum stops abruptly and above it there is only the noise of
 * the last bit. A recording that was never lossy keeps content up to about 21 to 22 kHz at 44.1 kHz,
 * or rolls off gradually. Likewise, a "hi-res" file resampled from 44.1 or 48 kHz audio has nothing
 * above 22 to 24 kHz, and a 24-bit file made from 16-bit audio has eight low bits that are always zero.
 *
 * [Accumulator] takes decoded samples, averages their power spectra over loud passages (Hann
 * windows, half overlapping) and counts the bits the samples use. [Report] holds the measurements
 * and [Report.cutoffHz] the steep cut-off, if one was found.
 */
object SpectrumCheck {

    /** Loudness below which a window is skipped, in dB relative to full scale. */
    const val GATE_DBFS = -45.0

    /** Smallest level drop that counts as a cut-off, in dB. */
    const val CLIFF_DB = 25.0

    /** Power above the last bit's noise that counts as content: 10 dB. */
    private const val CONTENT_ABOVE_FLOOR = 10.0

    /** Smallest fall within about 700 Hz that counts as a step (see [findStep]), in dB. */
    const val STEP_DB = 12.0

    /** Steps are looked for up to this frequency, the lowest top that can confirm a CD-band file, in Hz. */
    const val STEP_UNTIL_HZ = 20_500

    /** Rise of the noise above its lowest point near the top of the band that marks shaped noise, in dB. */
    const val NOISE_RISE_DB = 8.0

    /** Highest level above the last bit's flat noise at which that lowest point still counts as noise, in dB. */
    private const val NOISE_LOW_DB = 30.0

    /** Measurements of one analysed stretch of audio. */
    data class Report(
        val sampleRate: Int,
        val bitsPerSample: Int,
        val channels: Int,
        /** Seconds of audio that were analysed. */
        val seconds: Double,
        /** Windows loud enough to be measured. */
        val loudWindows: Int,
        /** The frequency at which the spectrum stops abruptly, or null when it does not. */
        val cutoffHz: Int?,
        /** How far the level falls at [cutoffHz], in dB. */
        val cliffDb: Double,
        /** The highest frequency that still carries content above the measured noise floor. */
        val topHz: Int,
        /** Bits per sample that carry information; lower than [bitsPerSample] for padded audio. */
        val usedBits: Int,
        /**
         * A sharp fall in level below [STEP_UNTIL_HZ] in a file of up to 48 kHz that is not a clean
         * cut-off because something quieter continues above it (see [findStep]), or null.
         */
        val stepHz: Int? = null,
        /** How far the level falls at [stepHz], in dB. */
        val stepDb: Double = 0.0,
        /**
         * Where noise that rises toward the top of the band begins in a file of up to 48 kHz, or
         * null when there is none (see [risingNoiseFrom]). [topHz] does not count that noise.
         */
        val noiseFromHz: Int? = null,
    )

    /** Collects windows of decoded audio and turns them into a [Report]. */
    class Accumulator(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        private val maxWindows: Int = 400,
    ) {
        private val size = fftSize(sampleRate)
        private val hop = size / 2
        private val window = DoubleArray(size) { i -> 0.5 - 0.5 * cos(2 * PI * i / size) }
        private val left = DoubleArray(size)
        private val right = DoubleArray(size)
        private var fill = 0
        private val power = DoubleArray(size / 2 + 1)
        private val absolute = DoubleArray(size / 2 + 1)
        private val re = DoubleArray(size)
        private val im = DoubleArray(size)
        private val spectrum = DoubleArray(size / 2 + 1)
        private val fft = Fft(size)
        private val scale = 1.0 / (1L shl (bitsPerSample - 1)).toDouble()
        private var bitsOr = 0
        private var frames = 0L
        var loudWindows = 0
            private set
        var windows = 0
            private set

        /** True once enough loud windows were measured. */
        val full: Boolean get() = loudWindows >= maxWindows

        /** Adds one decoded block; [samples] holds one array per channel, each at least [count] long. */
        fun add(samples: Array<IntArray>, count: Int) {
            val l = samples[0]
            val r = if (samples.size > 1) samples[1] else samples[0]
            for (i in 0 until count) {
                val a = l[i]
                val b = r[i]
                bitsOr = bitsOr or a or b
                left[fill] = a * scale
                right[fill] = b * scale
                fill++
                if (fill == size) {
                    measure()
                    System.arraycopy(left, hop, left, 0, size - hop)
                    System.arraycopy(right, hop, right, 0, size - hop)
                    fill = size - hop
                }
            }
            frames += count
        }

        private fun measure() {
            windows++
            if (full) return
            var energy = 0.0
            for (i in 0 until size) {
                val m = (left[i] + right[i]) * 0.5
                energy += m * m
            }
            val rms = sqrt(energy / size)
            if (rms <= 0.0 || 20 * log10(rms) < GATE_DBFS) return
            // Both channels in one complex transform: left as the real part, right as the imaginary part.
            for (i in 0 until size) {
                re[i] = left[i] * window[i]
                im[i] = right[i] * window[i]
            }
            fft.transform(re, im)
            val half = size / 2
            var total = 0.0
            for (k in 0..half) {
                val j = (size - k) % size
                val lr = (re[k] + re[j]) * 0.5
                val li = (im[k] - im[j]) * 0.5
                val rr = (im[k] + im[j]) * 0.5
                val ri = (re[j] - re[k]) * 0.5
                val p = lr * lr + li * li + rr * rr + ri * ri
                spectrum[k] = p
                total += p
            }
            if (total <= 0.0) return
            for (k in 0..half) {
                power[k] += spectrum[k] / total
                absolute[k] += spectrum[k]
            }
            loudWindows++
        }

        /** The measurements so far. */
        fun report(): Report {
            val bins = power.size
            val binHz = sampleRate.toDouble() / size
            val bandHz = if (sampleRate > 50_000) 200 else 100
            val nyquist = sampleRate / 2
            val bands = nyquist / bandHz
            val level = DoubleArray(bands)
            for (b in 0 until bands) {
                val from = (b * bandHz / binHz).toInt().coerceIn(1, bins - 1)
                val until = (((b + 1) * bandHz) / binHz).toInt().coerceIn(from + 1, bins)
                var sum = 0.0
                for (k in from until until) sum += power[k]
                level[b] = 10 * log10(sum / (until - from) / max(1, loudWindows) + 1e-30)
            }
            val usedBits = if (bitsOr == 0) 0 else bitsPerSample - Integer.numberOfTrailingZeros(bitsOr)
            if (loudWindows == 0) {
                return Report(sampleRate, bitsPerSample, channels, frames.toDouble() / sampleRate, 0, null, 0.0, 0, usedBits)
            }
            val reference = meanDb(level, 1_000 / bandHz, 6_000 / bandHz)
            val cliff = findCliff(level, bandHz, nyquist, reference)
            // Content is whatever stands clearly above the noise of the last bit: dithered
            // quantization noise of the stored bit depth, as it appears in this transform (both
            // channels, Hann window). Audio decoded from a lossy file has only that noise above its
            // cut-off.
            val lsb = 1.0 / (1L shl (bitsPerSample - 1)).toDouble()
            val floorPerBin = 2 * (lsb * lsb / 4) * size * 0.375
            // Each band's mean power relative to that flat noise, in dB.
            val aboveFloor = DoubleArray(bands)
            for (b in 0 until bands) {
                val from = (b * bandHz / binHz).toInt().coerceIn(1, bins - 1)
                val until = (((b + 1) * bandHz) / binHz).toInt().coerceIn(from + 1, bins)
                var sum = 0.0
                for (k in from until until) sum += absolute[k]
                aboveFloor[b] = 10 * log10(sum / (until - from) / loudWindows / floorPerBin + 1e-30)
            }
            // Shaped dither, added when audio is reduced to 16 bits, rises toward the top of the
            // band and can stand well above the flat noise. Above a lossy encoder's cut-off it is
            // all there is, so it is not counted as content (see risingNoiseFrom).
            val cdBand = sampleRate <= 50_000
            val noiseFrom = if (cdBand) risingNoiseFrom(aboveFloor, bandHz) else null
            val searchUntil = noiseFrom?.let { it / bandHz } ?: bands
            var top = 0
            for (b in searchUntil - 1 downTo 0) {
                if (aboveFloor[b] >= 10 * log10(CONTENT_ABOVE_FLOOR)) {
                    top = (b + 1) * bandHz
                    break
                }
            }
            val step = if (cdBand) findStep(level, bandHz) else null
            return Report(
                sampleRate = sampleRate,
                bitsPerSample = bitsPerSample,
                channels = channels,
                seconds = frames.toDouble() / sampleRate,
                loudWindows = loudWindows,
                cutoffHz = cliff?.first,
                cliffDb = cliff?.second ?: 0.0,
                topHz = top,
                usedBits = usedBits,
                stepHz = step?.first,
                stepDb = step?.second ?: 0.0,
                noiseFromHz = noiseFrom,
            )
        }
    }

    /**
     * Finds a step: a fall of at least [STEP_DB] within about 700 Hz between 12 kHz and
     * [STEP_UNTIL_HZ], after which the level stays at least [STEP_DB] - 3 dB lower for the next
     * 1.5 kHz.
     * [level] holds band levels [bandHz] wide. Returns the frequency of the step and the size of
     * the fall, or null.
     *
     * A lossy encoder's low-pass filter leaves such a step. [findCliff] only reports cut-offs
     * above which nothing but the last bit's noise remains; a step is also found when something
     * quieter fills the band above the filter, such as clipping or limiting applied after the
     * audio was decoded, or shaped dither. Recordings that were never lossy roll off far more
     * gradually than 12 dB in 700 Hz below 20.5 kHz.
     */
    internal fun findStep(level: DoubleArray, bandHz: Int): Pair<Int, Double>? {
        val bands = level.size
        val edgeGuard = 200 / bandHz + 1
        val span = (500 / bandHz).coerceAtLeast(2)
        val gap = (100 / bandHz).coerceAtLeast(1)
        val last = min(STEP_UNTIL_HZ / bandHz, bands - edgeGuard - span - gap)
        var best = -1
        var bestDrop = 0.0
        var bestBelow = 0.0
        var bestAfter = 0.0
        for (c in (12_000 / bandHz)..last) {
            val below = median(level, c - gap - span, c - gap)
            val after = median(level, c + gap, c + gap + span)
            val drop = below - after
            if (drop < STEP_DB) continue
            // The level must stay down: a dip that recovers within 1.5 kHz is part of the music.
            val reach = min(c + 1_500 / bandHz, bands - edgeGuard)
            var stays = true
            var b = c + gap
            while (b + span <= reach) {
                if (median(level, b, b + span) > below - (STEP_DB - 3.0)) {
                    stays = false
                    break
                }
                b++
            }
            if (!stays) continue
            if (drop > bestDrop) {
                best = c
                bestDrop = drop
                bestBelow = below
                bestAfter = after
            }
        }
        if (best < 0) return null
        val middle = (bestBelow + bestAfter) / 2
        var edge = best
        for (b in min(bands - 1, best + gap + span) downTo max(0, best - gap - span)) {
            if (level[b] >= middle) {
                edge = b + 1
                break
            }
        }
        return edge * bandHz to bestDrop
    }

    /**
     * Finds noise that rises toward the top of the band. [aboveFloor] holds band levels [bandHz]
     * wide in dB above the last bit's flat noise. Between 14 kHz and the top, the lowest point of
     * the levels (smoothed over 500 Hz) must lie within [NOISE_LOW_DB] of that noise, and from
     * there the levels must rise by at least [NOISE_RISE_DB] to a highest point in the top 3 kHz
     * of the band. Music falls toward the top of the band; shaped dither rises. Returns the
     * frequency of the lowest point, or null.
     */
    internal fun risingNoiseFrom(aboveFloor: DoubleArray, bandHz: Int): Int? {
        val bands = aboveFloor.size
        val span = (500 / bandHz).coerceAtLeast(2)
        val first = 14_000 / bandHz
        val last = bands - (200 / bandHz + 1) - span
        if (last - first < 2 * span) return null
        var lowBand = -1
        var low = Double.POSITIVE_INFINITY
        for (b in first..last) {
            val value = median(aboveFloor, b, b + span)
            if (value < low) {
                low = value
                lowBand = b
            }
        }
        if (lowBand < 0 || low > NOISE_LOW_DB) return null
        var peak = Double.NEGATIVE_INFINITY
        var peakBand = -1
        for (b in lowBand + 1..last) {
            val value = median(aboveFloor, b, b + span)
            if (value > peak) {
                peak = value
                peakBand = b
            }
        }
        val topRegion = bands - 3_000 / bandHz
        return if (peakBand >= topRegion && peak >= low + NOISE_RISE_DB) lowBand * bandHz else null
    }

    /**
     * Finds the frequency where the band levels fall by at least [CLIFF_DB] within about a kilohertz
     * and stay low up to the top of the spectrum. Returns the cut-off frequency and the size of the
     * fall, or null.
     */
    internal fun findCliff(level: DoubleArray, bandHz: Int, nyquist: Int, reference: Double): Pair<Int, Double>? {
        val bands = level.size
        val edgeGuard = 200 / bandHz + 1
        var best = -1
        var bestDrop = 0.0
        var bestBelow = 0.0
        var bestAbove = 0.0
        for (c in (10_000 / bandHz) until (bands - edgeGuard - 3)) {
            val below = median(level, c - 1_200 / bandHz, c - 200 / bandHz)
            val aboveStart = c + 200 / bandHz
            val aboveEnd = min(c + 1_500 / bandHz, bands - edgeGuard)
            if (aboveEnd - aboveStart < 3) continue
            val above = median(level, aboveStart, aboveEnd)
            val drop = below - above
            if (drop < CLIFF_DB) continue
            var rest = Double.NEGATIVE_INFINITY
            for (b in aboveStart until bands - edgeGuard) rest = max(rest, level[b])
            if (rest > below - 18.0) continue
            if (above > reference - 45.0) continue
            if (drop > bestDrop) {
                best = c
                bestDrop = drop
                bestBelow = below
                bestAbove = above
            }
        }
        if (best < 0) return null
        // The cut-off is the top of the last band still above the middle of the fall.
        val middle = (bestBelow + bestAbove) / 2
        var edge = best
        for (b in min(bands - 1, best + 500 / bandHz) downTo max(0, best - 1_500 / bandHz)) {
            if (level[b] >= middle) {
                edge = b + 1
                break
            }
        }
        return (edge * bandHz).coerceAtMost(nyquist) to bestDrop
    }

    private fun median(level: DoubleArray, from: Int, until: Int): Double {
        val a = from.coerceIn(0, level.size)
        val b = until.coerceIn(a, level.size)
        if (b <= a) return Double.NEGATIVE_INFINITY
        val values = level.copyOfRange(a, b).also { it.sort() }
        return values[values.size / 2]
    }

    private fun meanDb(level: DoubleArray, from: Int, until: Int): Double {
        var sum = 0.0
        var n = 0
        for (b in from.coerceAtLeast(0) until until.coerceAtMost(level.size)) {
            sum += Math.pow(10.0, level[b] / 10)
            n++
        }
        return if (n == 0) -300.0 else 10 * log10(sum / n + 1e-30)
    }

    /** About 5 Hz per bin at 44.1 and 48 kHz, and the same window length in time at higher rates. */
    internal fun fftSize(sampleRate: Int): Int = when {
        sampleRate <= 50_000 -> 8_192
        sampleRate <= 100_000 -> 16_384
        else -> 32_768
    }

    /** An in-place radix-2 complex FFT of a fixed size. */
    internal class Fft(private val n: Int) {
        private val cos = DoubleArray(n / 2) { cos(2 * PI * it / n) }
        private val sin = DoubleArray(n / 2) { -sin(2 * PI * it / n) }
        private val reverse = IntArray(n).also { r ->
            val bits = Integer.numberOfTrailingZeros(n)
            for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
        }

        fun transform(re: DoubleArray, im: DoubleArray) {
            for (i in 0 until n) {
                val j = reverse[i]
                if (j > i) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var length = 2
            while (length <= n) {
                val halfLength = length / 2
                val step = n / length
                var start = 0
                while (start < n) {
                    var k = 0
                    for (j in start until start + halfLength) {
                        val wr = cos[k]
                        val wi = sin[k]
                        val xr = re[j + halfLength] * wr - im[j + halfLength] * wi
                        val xi = re[j + halfLength] * wi + im[j + halfLength] * wr
                        re[j + halfLength] = re[j] - xr
                        im[j + halfLength] = im[j] - xi
                        re[j] += xr
                        im[j] += xi
                        k += step
                    }
                    start += length
                }
                length = length shl 1
            }
        }
    }
}

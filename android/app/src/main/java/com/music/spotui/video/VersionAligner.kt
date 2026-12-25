/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The measurement (an RMS energy envelope at 10 ms steps over a 40 ms window, a normalized
 * cross-correlation searched over ±40 s with at least 3 s of overlap and a confidence of at least
 * 0.40, and a refusal of peaks on the edge of the searched range) is adapted from BitChord
 * (app/src/main/java/com/music/bitchord/playback/smart/VersionAudioAligner.kt, commit
 * 84e796cd9145d7e4f3ded092b40fcdda0d31b5b2), GPL-3.0, by Kushagra Singh and contributors.
 */

package com.music.spotui.video

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds how far apart two versions of one recording are, for example a song and its music video
 * with a spoken intro, by comparing the loudness of their openings over time.
 *
 * Each opening is reduced to an energy envelope: the RMS level of every 40 ms window, one value
 * every 10 ms. The envelopes are compared at every shift up to [MAX_LAG_MS] in either direction,
 * and the shift where they agree best is the offset, when the agreement is strong enough to
 * believe. Pure, for unit tests.
 */
object VersionAligner {
    /** Distance between two envelope values. */
    const val HOP_MS = 10

    /** Length of the window each envelope value measures. */
    const val WINDOW_HOPS = 4

    /** Largest offset searched for, in either direction. */
    const val MAX_LAG_MS = 180_000L

    /** Least overlap between the two openings at a shift that is considered; a few seconds of any song fit many places. */
    const val MIN_OVERLAP_MS = 10_000L

    /** How far the shifts found for the loudness and for its rises may differ to confirm each other. */
    private const val AGREE_HOPS = 5

    /** Added to a level before its logarithm, so the noise of a silent passage does not count as a rise. */
    private const val SILENCE = 1e-3f

    /** Least normalized correlation that is taken as a match. */
    const val MIN_CONFIDENCE = 0.40

    /** The best shift found: [lagHops] steps of [HOP_MS], its [confidence], and the range searched. */
    data class Correlation(val lagHops: Int, val confidence: Double, val floor: Int, val ceiling: Int)

    /**
     * The envelope of an opening from its per-step energies: [hopEnergy] holds the sum of
     * squared samples of each 10 ms step, and [hopSamples] the samples in one step.
     */
    fun envelope(hopEnergy: DoubleArray, hopSamples: Int): FloatArray {
        val frames = hopEnergy.size - WINDOW_HOPS + 1
        if (frames <= 0 || hopSamples <= 0) return FloatArray(0)
        val out = FloatArray(frames)
        val window = (hopSamples * WINDOW_HOPS).toDouble()
        var sum = 0.0
        for (i in 0 until WINDOW_HOPS) sum += hopEnergy[i]
        for (i in 0 until frames) {
            if (i > 0) sum += hopEnergy[i + WINDOW_HOPS - 1] - hopEnergy[i - 1]
            out[i] = sqrt(max(0.0, sum) / window).toFloat()
        }
        return out
    }

    /**
     * The offset in milliseconds to add to a moment of the version [from] to reach the same moment
     * of the version [to], or null when the openings do not agree well enough or the best shift
     * lies on the edge of the range that could be searched.
     *
     * A song repeats itself, so the loudness of another verse can agree better than that of the
     * same one in a different mix. The moments where the sound gets louder ([rises]) are compared
     * on their own, and only a shift that both comparisons find counts.
     */
    fun offsetMs(from: FloatArray, to: FloatArray): Long? = offsetMs(correlate(from, to), correlate(rises(from), rises(to)))

    /** [offsetMs] of the comparisons of the [loudness] and of its [rises]. */
    fun offsetMs(loudness: Correlation, rises: Correlation): Long? {
        if (loudness.confidence < MIN_CONFIDENCE || rises.confidence < MIN_CONFIDENCE) return null
        if (abs(loudness.lagHops - rises.lagHops) > AGREE_HOPS) return null
        if (loudness.lagHops == loudness.floor || loudness.lagHops == loudness.ceiling) return null
        return loudness.lagHops.toLong() * HOP_MS
    }

    /** How much louder each moment of [envelope] is than 40 ms before, on a logarithmic scale; 0 where it is not. */
    fun rises(envelope: FloatArray): FloatArray {
        val levels = FloatArray(envelope.size) { ln(envelope[it] + SILENCE) }
        return FloatArray((envelope.size - WINDOW_HOPS).coerceAtLeast(0)) { max(0f, levels[it + WINDOW_HOPS] - levels[it]) }
    }

    /**
     * Normalized cross-correlation of two envelopes. A positive lag means an event of [to] comes
     * later than the same event of [from]: `to[i + lag]` matches `from[i]`.
     */
    fun correlate(from: FloatArray, to: FloatArray): Correlation {
        if (from.isEmpty() || to.isEmpty()) return Correlation(0, 0.0, 0, 0)
        val maxLag = (MAX_LAG_MS / HOP_MS).toInt()
        val minOverlap = (MIN_OVERLAP_MS / HOP_MS).toInt()
        val floor = max(-maxLag, -(from.size - minOverlap))
        val ceiling = min(maxLag, to.size - minOverlap)
        if (floor > ceiling) return Correlation(0, 0.0, 0, 0)

        val cross = crossTerms(from, to)
        val fromSum = prefix(from, squared = false)
        val fromSquares = prefix(from, squared = true)
        val toSum = prefix(to, squared = false)
        val toSquares = prefix(to, squared = true)

        var bestLag = 0
        var best = -1.0
        for (lag in floor..ceiling) {
            val fromStart = max(0, -lag)
            val toStart = max(0, lag)
            val n = min(from.size - fromStart, to.size - toStart)
            if (n < minOverlap) continue
            val sumFrom = fromSum[fromStart + n] - fromSum[fromStart]
            val sumTo = toSum[toStart + n] - toSum[toStart]
            val sqFrom = fromSquares[fromStart + n] - fromSquares[fromStart]
            val sqTo = toSquares[toStart + n] - toSquares[toStart]
            // Centred cross term and variances over the overlap: Σ(x−x̄)(y−ȳ) = Σxy − ΣxΣy/n.
            val numerator = cross[lag + from.size - 1] - sumFrom * sumTo / n
            val varFrom = sqFrom - sumFrom * sumFrom / n
            val varTo = sqTo - sumTo * sumTo / n
            val denominator = sqrt(varFrom * varTo)
            if (denominator > 1e-9) {
                val r = numerator / denominator
                if (r > best) {
                    best = r
                    bestLag = lag
                }
            }
        }
        return Correlation(bestLag, best, floor, ceiling)
    }

    private fun prefix(values: FloatArray, squared: Boolean): DoubleArray {
        val out = DoubleArray(values.size + 1)
        for (i in values.indices) {
            val v = values[i].toDouble()
            out[i + 1] = out[i] + if (squared) v * v else v
        }
        return out
    }

    /**
     * Σ from[i]·to[i + lag] for every lag from −(from.size − 1) to to.size − 1, at index
     * `lag + from.size − 1`, computed with one zero-padded FFT pair.
     */
    internal fun crossTerms(from: FloatArray, to: FloatArray): DoubleArray {
        val length = from.size + to.size - 1
        var size = 1
        while (size < length) size = size shl 1
        val aRe = DoubleArray(size)
        val aIm = DoubleArray(size)
        val bRe = DoubleArray(size)
        val bIm = DoubleArray(size)
        // The reversed [from] turns the convolution into the correlation.
        for (i in from.indices) aRe[i] = from[from.size - 1 - i].toDouble()
        for (i in to.indices) bRe[i] = to[i].toDouble()
        fft(aRe, aIm, inverse = false)
        fft(bRe, bIm, inverse = false)
        for (i in 0 until size) {
            val re = aRe[i] * bRe[i] - aIm[i] * bIm[i]
            val im = aRe[i] * bIm[i] + aIm[i] * bRe[i]
            aRe[i] = re
            aIm[i] = im
        }
        fft(aRe, aIm, inverse = true)
        return DoubleArray(length) { aRe[it] }
    }

    /** In-place iterative radix-2 FFT; the inverse is scaled by 1/n. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val angle = 2 * PI / len * if (inverse) 1 else -1
            val wRe = cos(angle)
            val wIm = sin(angle)
            var start = 0
            while (start < n) {
                var curRe = 1.0
                var curIm = 0.0
                for (k in 0 until len / 2) {
                    val a = start + k
                    val b = a + len / 2
                    val tRe = re[b] * curRe - im[b] * curIm
                    val tIm = re[b] * curIm + im[b] * curRe
                    re[b] = re[a] - tRe
                    im[b] = im[a] - tIm
                    re[a] += tRe
                    im[a] += tIm
                    val nextRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
                }
                start += len
            }
            len = len shl 1
        }
        if (inverse) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }
}

/**
 * How the moments of a song and of its music video correspond: the video is the song moved by
 * [offsetMs] (positive when the video adds an intro). Positions outside the other version are
 * held to its start and end.
 */
data class VersionTiming(val offsetMs: Long, val songMs: Long, val videoMs: Long, val measured: Boolean) {
    /** The moment of the video that plays [songPositionMs] of the song. */
    fun toVideo(songPositionMs: Long): Long = clamp(songPositionMs + offsetMs, videoMs)

    /** The moment of the song that [videoPositionMs] of the video plays. */
    fun toSong(videoPositionMs: Long): Long = clamp(videoPositionMs - offsetMs, songMs)

    /** Whether a moment of the song is the same moment of the video, for features that follow the song's timeline. */
    val sameTimeline: Boolean
        get() = measured && kotlin.math.abs(offsetMs) <= 250L ||
            !measured && songMs > 0L && videoMs > 0L && kotlin.math.abs(videoMs - songMs) <= 4_000L

    /**
     * This timing for a switch at [songPositionMs]. A video that ended well before that moment, for
     * example of a shortened version of the song, plays from the start of its music instead of
     * from its last second; going back continues the song from where it was left.
     */
    fun startingAt(songPositionMs: Long): VersionTiming =
        if (videoMs > 0L && songPositionMs + offsetMs > videoMs + PAST_END_MS) {
            copy(offsetMs = offsetMs.coerceAtLeast(0L) - songPositionMs, measured = false)
        } else {
            this
        }

    private fun clamp(value: Long, length: Long): Long {
        val upper = if (length > 0L) (length - 1_000L).coerceAtLeast(0L) else Long.MAX_VALUE
        return value.coerceIn(0L, upper)
    }

    private companion object {
        /** A moment this far past the end of the video is one that the video does not have. */
        const val PAST_END_MS = 10_000L
    }
}

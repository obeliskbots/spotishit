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

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cases where a file decoded from a lossy one must not be verified although something fills the
 * band above the encoder's cut-off: shaped dither added when the audio was reduced to 16 bits,
 * or clipping applied after decoding. Genuine full-band audio with the same treatment must still
 * be verified, and too little audio must not be.
 */
class LosslessVerdictTest {

    /**
     * Synthetic music like LosslessCheckTest's: random-phase noise with a falling spectrum, built
     * in one inverse transform so that a cut-off is exact. [noiseDb] gives the level of added
     * noise per frequency in dB above the flat noise of the last bit (shaped dither); without it,
     * flat TPDF dither is used. Samples beyond full scale are clipped.
     */
    private fun synth(
        rate: Int,
        log2: Int,
        bits: Int,
        cutoffHz: Int? = null,
        rolloffFromHz: Int? = null,
        gainDb: Double = 0.0,
        noiseDb: ((Double) -> Double)? = null,
        seed: Int = 1,
    ): Array<IntArray> {
        val n = 1 shl log2
        val random = Random(seed)
        val fft = SpectrumCheck.Fft(n)
        return Array(2) {
            val re = DoubleArray(n)
            val im = DoubleArray(n)
            for (k in 1 until n / 2) {
                val f = k.toDouble() * rate / n
                if (cutoffHz != null && f > cutoffHz) continue
                var amplitude = 1.0 / (f / 100.0).coerceAtLeast(1.0).pow(0.8)
                if (rolloffFromHz != null && f > rolloffFromHz) amplitude *= (rolloffFromHz / f).pow(2.0)
                val phase = random.nextDouble() * 2 * PI
                re[k] = amplitude * cos(phase)
                im[k] = amplitude * sin(phase)
                re[n - k] = re[k]
                im[n - k] = -im[k]
            }
            for (i in 0 until n) im[i] = -im[i]
            fft.transform(re, im)
            var peak = 0.0
            for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(re[i]))
            val full = (1 shl (bits - 1)) - 1
            val gain = 0.7 * full / peak * 10.0.pow(gainDb / 20)
            val noise = noiseDb?.let { shapedNoise(n, rate, it, random, fft) }
            IntArray(n) { i ->
                val added = noise?.get(i) ?: (random.nextDouble() - random.nextDouble())
                (re[i] * gain + added).roundToInt().coerceIn(-full, full)
            }
        }
    }

    /** Noise whose power per frequency is [shapeDb] dB above flat TPDF dither (1/4 LSB squared per sample). */
    private fun shapedNoise(n: Int, rate: Int, shapeDb: (Double) -> Double, random: Random, fft: SpectrumCheck.Fft): DoubleArray {
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        // A flat spectrum of this amplitude in every bin gives a variance of 1/4 per sample.
        val flat = sqrt(0.25 / n)
        for (k in 1 until n / 2) {
            val f = k.toDouble() * rate / n
            val amplitude = flat * 10.0.pow(shapeDb(f) / 20)
            val phase = random.nextDouble() * 2 * PI
            re[k] = amplitude * cos(phase)
            im[k] = amplitude * sin(phase)
            re[n - k] = re[k]
            im[n - k] = -im[k]
        }
        for (i in 0 until n) im[i] = -im[i]
        fft.transform(re, im)
        return re
    }

    /** Shaped dither like the curves mastering tools use at 44.1 kHz: low in the midrange, rising steeply above 12 kHz. */
    private val shaped: (Double) -> Double = { f ->
        when {
            f < 12_000 -> -5.0
            f < 21_000 -> -5.0 + (f - 12_000) / 9_000 * 33.0
            else -> 28.0
        }
    }

    private fun report(rate: Int, bits: Int, samples: Array<IntArray>): SpectrumCheck.Report {
        val accumulator = SpectrumCheck.Accumulator(rate, 2, bits)
        var i = 0
        while (i < samples[0].size) {
            val count = minOf(4_096, samples[0].size - i)
            accumulator.add(Array(2) { ch -> samples[ch].copyOfRange(i, i + count) }, count)
            i += count
        }
        return accumulator.report()
    }

    @Test
    fun aLossyFileWithShapedDitherIsNotVerified() {
        // The dither rises to 28 dB above the flat noise near the top of the band, which counted
        // as content up to 22 kHz before; the cut at 16 kHz was not found because the dither
        // above it comes within 18 dB of the music below it.
        val r = report(44_100, 16, synth(44_100, 20, 16, cutoffHz = 16_000, rolloffFromHz = 6_000, gainDb = -10.0, noiseDb = shaped))
        val verdict = LosslessVerdict.of(r)
        assertNotEquals("$verdict $r", LosslessVerdict.Kind.VERIFIED, verdict.kind)
        assertEquals(LosslessVerdict.Kind.UNSURE, verdict.kind)
        assertNull(r.cutoffHz)
        val noise = requireNotNull(r.noiseFromHz) { "$r" }
        assertTrue("$r", noise in 15_500..17_000)
        assertTrue("$r", r.topHz <= 16_500)
        assertTrue(verdict.detail, verdict.detail.contains("noise"))
    }

    @Test
    fun aLossyFileClippedAfterDecodingIsNotVerified() {
        for ((cut, gain) in listOf(16_000 to 9.0, 16_000 to 12.0, 19_000 to 12.0)) {
            val r = report(44_100, 16, synth(44_100, 20, 16, cutoffHz = cut, gainDb = gain))
            val verdict = LosslessVerdict.of(r)
            // The clipping fills the band above the cut, so the old rules saw no cut-off and
            // content up to 22 kHz, and verified the file.
            assertNull("$r", r.cutoffHz)
            assertTrue("$r", r.topHz >= 20_500)
            val step = requireNotNull(r.stepHz) { "no step: $r" }
            assertTrue("$r", step in cut - 300..cut + 300)
            assertEquals("$verdict $r", LosslessVerdict.Kind.UNSURE, verdict.kind)
        }
    }

    @Test
    fun genuineFullBandAudioIsStillVerifiedWithShapedDitherOrClipping() {
        val cases = listOf(
            Triple(44_100, 16, synth(44_100, 20, 16, noiseDb = shaped)),
            Triple(44_100, 16, synth(44_100, 20, 16, rolloffFromHz = 6_000, gainDb = -10.0, noiseDb = shaped)),
            Triple(44_100, 16, synth(44_100, 20, 16, gainDb = 12.0)),
            Triple(44_100, 16, synth(44_100, 20, 16, rolloffFromHz = 8_000, gainDb = 12.0)),
            Triple(48_000, 24, synth(48_000, 20, 24, rolloffFromHz = 9_000)),
        )
        for ((rate, bits, samples) in cases) {
            val r = report(rate, bits, samples)
            val verdict = LosslessVerdict.of(r)
            assertEquals("$verdict $r", LosslessVerdict.Kind.VERIFIED, verdict.kind)
            assertNull("$r", r.stepHz)
            assertNull("$r", r.noiseFromHz)
        }
    }

    @Test
    fun tooLittleAudioIsNotVerifiedAndAsksForMore() {
        // About six seconds: enough for a result, not enough to verify.
        val samples = synth(44_100, 18, 16)
        val r = report(44_100, 16, samples)
        assertTrue("$r", r.loudWindows in LosslessVerdict.MIN_LOUD_WINDOWS until LosslessVerdict.CONFIRM_WINDOWS)
        val verdict = LosslessVerdict.of(r)
        assertEquals(verdict.detail, LosslessVerdict.Kind.UNSURE, verdict.kind)
        assertTrue(LosslessVerdict.wantsMoreAudio(LosslessAnalysis.Result(verdict, r, null)))
        // A lossy cut-off is reported from the same amount of audio, and needs no more.
        val lossy = report(44_100, 16, synth(44_100, 18, 16, cutoffHz = 16_000))
        val lossyVerdict = LosslessVerdict.of(lossy)
        assertEquals(LosslessVerdict.Kind.LOSSY_SOURCE, lossyVerdict.kind)
        assertTrue(!LosslessVerdict.wantsMoreAudio(LosslessAnalysis.Result(lossyVerdict, lossy, null)))
    }

    @Test
    fun aFlacFileMadeFromALossyOneIsJudgedByItsAudio() {
        // The container and codec say FLAC; only the audio decides.
        val samples = synth(44_100, 20, 16, cutoffHz = 16_000)
        val out = ByteArrayOutputStream()
        val encoder = FlacEncoder(out, 44_100, 2, 16)
        encoder.write(samples, samples[0].size)
        val info = encoder.finish()
        val bytes = out.toByteArray()
        System.arraycopy(info, 0, bytes, FlacEncoder.STREAMINFO_OFFSET.toInt(), info.size)
        val result = LosslessAnalysis.analyse(bytes, bytes.size, skipSeconds = 0.0, maxSeconds = 40.0)
        assertNotNull(result.report)
        assertEquals(result.verdict.detail, LosslessVerdict.Kind.LOSSY_SOURCE, result.verdict.kind)
    }

    @Test
    fun findsStepsButNotSlopesOrDips() {
        // 100 Hz bands up to 22 kHz.
        val step = DoubleArray(220) { b -> if (b < 170) -60.0 - b * 0.05 else -90.0 }
        val found = requireNotNull(SpectrumCheck.findStep(step, 100))
        assertTrue("$found", found.first in 16_800..17_200)
        assertTrue("$found", found.second >= 19.0)
        // A steep but gradual fall: 8 dB per kHz.
        assertNull(SpectrumCheck.findStep(DoubleArray(220) { b -> -60.0 - maxOf(0, b - 120) * 0.8 }, 100))
        // A dip that recovers within a kilohertz.
        assertNull(SpectrumCheck.findStep(DoubleArray(220) { b -> if (b in 160..166) -80.0 else -60.0 }, 100))
        // A step above 20.5 kHz is left to the cut-off rules.
        assertNull(SpectrumCheck.findStep(DoubleArray(220) { b -> if (b < 212) -60.0 else -80.0 }, 100))
    }

    @Test
    fun findsNoiseThatRisesTowardTheTop() {
        // Music falling into the flat noise, then noise rising by 20 dB toward the top.
        val rising = DoubleArray(220) { b -> if (b < 160) 60.0 - (b - 100).coerceAtLeast(0) * 0.9 else 6.0 + (b - 160) * 0.35 }
        val from = requireNotNull(SpectrumCheck.risingNoiseFrom(rising, 100))
        assertTrue("$from", from in 15_500..16_500)
        // Flat noise above the music is not shaped dither.
        assertNull(SpectrumCheck.risingNoiseFrom(DoubleArray(220) { b -> maxOf(0.0, 60.0 - (b - 100).coerceAtLeast(0) * 0.9) }, 100))
        // Music that stays well above the noise is not judged, even with a bump near the top.
        assertNull(SpectrumCheck.risingNoiseFrom(DoubleArray(220) { b -> if (b > 200) 60.0 else 45.0 }, 100))
    }
}

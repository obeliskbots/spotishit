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
package com.music.spotui.wear.shared

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.TreeMap
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/**
 * An audio fingerprint in the format Shazam's public tag service accepts, made from 16 kHz mono
 * microphone audio.
 *
 * The audio is analysed in steps of 128 samples with a 2048-point Hann-windowed FFT. Spectral peaks
 * that stand out from their neighbours in frequency and in time are kept in four frequency bands
 * (250-520, 520-1450, 1450-3500 and 3500-5500 Hz), and the peaks are written in the service's binary
 * layout with a CRC-32. The format is the one documented by the SongRec project (GPL-3.0); this is
 * an independent implementation of that description.
 */
class RecognitionSignature private constructor(
    val sampleRate: Int,
    val sampleCount: Int,
    private val peaks: TreeMap<Int, List<Peak>>,
) {
    /** One peak: the analysis step it was found in, its magnitude and its frequency in 1/64 bins. */
    class Peak(val pass: Int, val magnitude: Int, val bin: Int)

    val durationMs: Long get() = sampleCount * 1000L / sampleRate

    /** The number of peaks found, all bands together. */
    val peakCount: Int get() = peaks.values.sumOf { it.size }

    /** The binary signature. */
    fun encode(): ByteArray {
        val contents = ByteArrayOutputStream()
        for ((band, list) in peaks) {
            val body = ByteArrayOutputStream()
            var pass = 0
            for (peak in list) {
                if (peak.pass - pass >= 255) {
                    body.write(0xff)
                    body.writeInt32(peak.pass)
                    pass = peak.pass
                }
                body.write(peak.pass - pass)
                body.writeInt16(peak.magnitude)
                body.writeInt16(peak.bin)
                pass = peak.pass
            }
            val bytes = body.toByteArray()
            contents.writeInt32(0x60030040 + band)
            contents.writeInt32(bytes.size)
            contents.write(bytes)
            repeat((4 - bytes.size % 4) % 4) { contents.write(0) }
        }
        val body = contents.toByteArray()
        val out = ByteArrayOutputStream()
        out.writeInt32(0xcafe2580.toInt())
        out.writeInt32(0) // CRC-32, written below.
        out.writeInt32(body.size + 8)
        out.writeInt32(0x94119c00.toInt())
        repeat(3) { out.writeInt32(0) }
        out.writeInt32(sampleRateId(sampleRate) shl 27)
        repeat(2) { out.writeInt32(0) }
        out.writeInt32(sampleCount + (sampleRate * 0.24).toInt())
        out.writeInt32((15 shl 19) + 0x40000)
        out.writeInt32(0x40000000)
        out.writeInt32(body.size + 8)
        out.write(body)
        val bytes = out.toByteArray()
        val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }.value.toInt()
        bytes[4] = crc.toByte()
        bytes[5] = (crc ushr 8).toByte()
        bytes[6] = (crc ushr 16).toByte()
        bytes[7] = (crc ushr 24).toByte()
        return bytes
    }

    /** The signature as the data address the tag service expects. */
    fun uri(): String = "data:audio/vnd.shazam.sig;base64," + Base64.getEncoder().encodeToString(encode())

    companion object {
        const val SAMPLE_RATE = 16_000

        /** Makes a signature from the first [count] samples of 16 kHz mono [samples]. */
        fun of(samples: ShortArray, count: Int = samples.size): RecognitionSignature =
            Listening().apply { add(samples, count) }.signature()

        private fun sampleRateId(rate: Int): Int = when (rate) {
            8_000 -> 1
            11_025 -> 2
            16_000 -> 3
            32_000 -> 4
            44_100 -> 5
            48_000 -> 6
            else -> throw IllegalArgumentException("Unsupported sample rate $rate")
        }

        private fun ByteArrayOutputStream.writeInt32(value: Int) {
            write(value and 0xff); write((value ushr 8) and 0xff); write((value ushr 16) and 0xff); write((value ushr 24) and 0xff)
        }

        private fun ByteArrayOutputStream.writeInt16(value: Int) {
            write(value and 0xff); write((value ushr 8) and 0xff)
        }
    }

    /**
     * Sound that is still coming in. It is analysed as it is added, so a signature of all of it can be
     * taken at any time without another pass over the beginning.
     */
    class Listening {
        private val generator = Generator()
        /** The samples of the step that is not complete yet. */
        private val step = ShortArray(128)
        private var count = 0

        /** Adds the first [length] samples of 16 kHz mono [samples]. */
        fun add(samples: ShortArray, length: Int = samples.size) {
            var at = 0
            while (at < length) {
                val filled = count and 127
                val n = minOf(128 - filled, length - at)
                System.arraycopy(samples, at, step, filled, n)
                at += n
                count += n
                if (count and 127 == 0) generator.feed(step)
            }
        }

        val durationMs: Long get() = count * 1000L / SAMPLE_RATE

        /** The signature of everything added so far. */
        fun signature(): RecognitionSignature =
            RecognitionSignature(SAMPLE_RATE, count, generator.peaks.mapValuesTo(TreeMap()) { (_, peaks) -> peaks.toList() })
    }

    /** The analysis: FFT, peak spreading and peak picking over ring buffers of 256 steps. */
    private class Generator {
        private val ring = ShortArray(2048)
        private var ringAt = 0
        private val fftOut = Array(256) { FloatArray(1025) }
        private var fftAt = 0
        private val spread = Array(256) { FloatArray(1025) }
        private var spreadAt = 0
        private var spreadWritten = 0
        val peaks = TreeMap<Int, MutableList<Peak>>()

        private val window = FloatArray(2048) { (0.5 - 0.5 * cos(2.0 * PI * (it + 1) / 2049.0)).toFloat() }
        private val re = DoubleArray(2048)
        private val im = DoubleArray(2048)
        private val cosTable = DoubleArray(1024) { cos(-2.0 * PI * it / 2048) }
        private val sinTable = DoubleArray(1024) { sin(-2.0 * PI * it / 2048) }
        private val bitrev = IntArray(2048) { Integer.reverse(it) ushr 21 }

        /** Analyses the next 128 samples. */
        fun feed(step: ShortArray) {
            System.arraycopy(step, 0, ring, ringAt, 128)
            ringAt = (ringAt + 128) and 2047
            fft()
            spreadPeaks()
            if (spreadWritten >= 46) recognize()
        }

        private fun fft() {
            for (i in 0 until 2048) {
                val j = bitrev[i]
                re[j] = ring[(i + ringAt) and 2047] * window[i].toDouble()
                im[j] = 0.0
            }
            var len = 2
            while (len <= 2048) {
                val half = len / 2
                val step = 2048 / len
                var i = 0
                while (i < 2048) {
                    for (k in 0 until half) {
                        val wr = cosTable[k * step]; val wi = sinTable[k * step]
                        val a = i + k; val b = a + half
                        val tr = re[b] * wr - im[b] * wi
                        val ti = re[b] * wi + im[b] * wr
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                    }
                    i += len
                }
                len = len shl 1
            }
            val out = fftOut[fftAt]
            for (k in 0..1024) out[k] = max(((re[k] * re[k] + im[k] * im[k]) / (1 shl 17)).toFloat(), 1e-10f)
            fftAt = (fftAt + 1) and 255
        }

        private fun spreadPeaks() {
            val last = fftOut[(fftAt - 1) and 255]
            val current = last.copyInto(spread[spreadAt])
            for (p in 0..1022) current[p] = max(current[p], max(current[p + 1], current[p + 2]))
            for (p in 0..1024) {
                var value = current[p]
                for (back in EARLIER_STEPS) {
                    val former = spread[(spreadAt + back) and 255]
                    former[p] = max(former[p], value)
                    value = former[p]
                }
            }
            spreadAt = (spreadAt + 1) and 255
            spreadWritten++
        }

        private fun recognize() {
            val minus46 = fftOut[(fftAt - 46) and 255]
            val minus49 = spread[(spreadAt - 49) and 255]
            for (bin in 10..1014) {
                val v = minus46[bin]
                if (v < 1f / 64f || v < minus49[bin - 1]) continue
                var neighbour = 0f
                for (offset in NEIGHBOURS) neighbour = max(neighbour, minus49[bin + offset])
                if (v <= neighbour) continue
                var around = neighbour
                for (offset in OTHER_STEPS) around = max(around, spread[(spreadAt + offset) and 255][bin - 1])
                if (v <= around) continue
                val magnitude = level(v)
                val before = level(minus46[bin - 1])
                val after = level(minus46[bin + 1])
                val variation1 = magnitude * 2 - before - after
                if (variation1 <= 0.0) continue
                val variation2 = (after - before) * 32 / variation1
                val corrected = (bin * 64 + variation2).toInt()
                val hz = corrected * (16_000.0 / 2 / 1024 / 64)
                val band = when {
                    hz < 250 -> continue
                    hz < 520 -> 0
                    hz < 1_450 -> 1
                    hz < 3_500 -> 2
                    hz < 5_501 -> 3
                    else -> continue
                }
                peaks.getOrPut(band) { ArrayList() } += Peak(spreadWritten - 46, magnitude.toInt(), corrected)
            }
        }

        private fun level(value: Float): Double = ln(max(1.0 / 64, value.toDouble())) * 1477.3 + 6144.0

        companion object {
            val EARLIER_STEPS = intArrayOf(-1, -3, -6)
            val NEIGHBOURS = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
            val OTHER_STEPS = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)
        }
    }
}

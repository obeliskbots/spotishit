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
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Encodes synthetic audio with [FlacEncoder] and decodes it with [FlacReader]: every sample must
 * come back exactly, and STREAMINFO must describe the stream (block and frame sizes, sample
 * count and the MD5 of the samples).
 */
class FlacEncoderTest {

    private class Encoded(val bytes: ByteArray, val encoder: FlacEncoder, val streamInfo: ByteArray)

    private fun encode(
        samples: Array<IntArray>,
        rate: Int,
        bits: Int,
        block: Int = 4096,
        chunk: Int = 1000,
        comments: List<Pair<String, String>> = emptyList(),
        pictures: List<FlacEncoder.Picture> = emptyList(),
    ): Encoded {
        val out = ByteArrayOutputStream()
        val encoder = FlacEncoder(out, rate, samples.size, bits, block, comments = comments, pictures = pictures)
        // Written in pieces that do not line up with the blocks, as a decoder hands them over.
        var from = 0
        val total = samples[0].size
        while (from < total) {
            val count = minOf(chunk, total - from)
            encoder.write(samples, count, from)
            from += count
        }
        val info = encoder.finish()
        val bytes = out.toByteArray()
        System.arraycopy(info, 0, bytes, FlacEncoder.STREAMINFO_OFFSET.toInt(), info.size)
        return Encoded(bytes, encoder, info)
    }

    /** Decodes every frame from the first one on; frames must follow each other without gaps. */
    private fun decode(encoded: Encoded): Pair<Array<IntArray>, List<Int>> {
        val info = assertNotNullValue(FlacReader.streamInfo(encoded.bytes))
        val total = info.totalSamples.toInt()
        val out = Array(info.channels) { IntArray(total) }
        val frameSizes = ArrayList<Int>()
        var filled = 0
        var next = encoded.encoder.headerBytes.toInt()
        FlacReader.decode(encoded.bytes, next, encoded.bytes.size, info) { frame ->
            assertEquals("frame at ${frame.offset} follows the one before", next, frame.offset)
            for (ch in 0 until info.channels) System.arraycopy(frame.samples[ch], 0, out[ch], filled, frame.blockSize)
            filled += frame.blockSize
            frameSizes += frame.length
            next = frame.offset + frame.length
            true
        }
        assertEquals("every byte belongs to a frame", encoded.bytes.size, next)
        assertEquals(total, filled)
        return out to frameSizes
    }

    private fun roundTrip(samples: Array<IntArray>, rate: Int, bits: Int, block: Int = 4096): Encoded {
        val encoded = encode(samples, rate, bits, block)
        val info = assertNotNullValue(FlacReader.streamInfo(encoded.bytes))
        assertEquals(rate, info.sampleRate)
        assertEquals(samples.size, info.channels)
        assertEquals(bits, info.bitsPerSample)
        assertEquals(samples[0].size.toLong(), info.totalSamples)
        assertArrayEquals("STREAMINFO MD5", SyntheticAlac.md5(samples, bits), info.md5)
        val (decoded, frames) = decode(encoded)
        for (ch in samples.indices) assertArrayEquals("channel $ch", samples[ch], decoded[ch])
        // STREAMINFO: block sizes at bytes 8..11 and frame sizes at 12..17 of the block body.
        val s = encoded.streamInfo
        val minBlock = u16(s, 0)
        val maxBlock = u16(s, 2)
        val minFrame = u24(s, 4)
        val maxFrame = u24(s, 7)
        val expectedBlock = if (samples[0].size >= block) block else maxOf(16, samples[0].size)
        assertEquals(expectedBlock, maxBlock)
        assertEquals(expectedBlock, minBlock)
        assertEquals(frames.minOrNull(), minFrame)
        assertEquals(frames.maxOrNull(), maxFrame)
        return encoded
    }

    private fun noise(channels: Int, n: Int, bits: Int, seed: Int = 7): Array<IntArray> {
        val random = Random(seed)
        val max = (1 shl (bits - 1)) - 1
        val min = -(1 shl (bits - 1))
        return Array(channels) { IntArray(n) { random.nextInt(min, max + 1) } }
    }

    private fun sine(n: Int, rate: Int, hz: Double, bits: Int, amplitude: Double = 0.8, phase: Double = 0.0): IntArray {
        val full = (1 shl (bits - 1)) - 1
        return IntArray(n) { (sin(2 * PI * hz * it / rate + phase) * amplitude * full).roundToInt() }
    }

    @Test
    fun silenceRoundTripsInConstantSubframes() {
        val encoded = roundTrip(Array(2) { IntArray(20_000) }, 44_100, 16)
        // Constant subframes: a few bytes per frame.
        assertTrue("size ${encoded.bytes.size}", encoded.bytes.size - encoded.encoder.headerBytes < 200)
    }

    @Test
    fun fullScaleNoiseRoundTripsAtSixteenBits() {
        val samples = noise(2, 30_000, 16).also {
            it[0][0] = -32_768
            it[1][0] = 32_767
            it[0][1] = 32_767
            it[1][1] = -32_768
        }
        roundTrip(samples, 44_100, 16)
    }

    @Test
    fun fullScaleNoiseRoundTripsAtTwentyFourBits() {
        val samples = noise(2, 30_000, 24, seed = 3).also {
            // The side channel of these needs 25 bits.
            it[0][5] = -(1 shl 23)
            it[1][5] = (1 shl 23) - 1
        }
        roundTrip(samples, 48_000, 24)
    }

    @Test
    fun sinesRoundTripAndCompress() {
        val n = 96_000
        val left = sine(n, 96_000, 1_000.0, 24)
        val right = sine(n, 96_000, 1_000.0, 24, amplitude = 0.79, phase = 0.01)
        val encoded = roundTrip(arrayOf(left, right), 96_000, 24)
        val pcm = n * 2 * 3
        assertTrue("compressed to ${encoded.bytes.size} of $pcm", encoded.bytes.size < pcm * 0.6)
        // Identical channels: the side channel is silent.
        roundTrip(arrayOf(left, left.copyOf()), 96_000, 24)
    }

    @Test
    fun monoAndOtherDepthsRoundTrip() {
        roundTrip(arrayOf(sine(20_000, 48_000, 440.0, 16)), 48_000, 16)
        roundTrip(noise(1, 9_000, 8), 22_050, 8)
        roundTrip(noise(2, 9_000, 12), 32_000, 12)
        roundTrip(Array(2) { ch -> sine(9_000, 44_100, 3_000.0 + ch, 20) }, 44_100, 20)
    }

    @Test
    fun aShortLastBlockAndShortFilesRoundTrip() {
        roundTrip(noise(2, 4096 * 3 + 17, 16), 44_100, 16)
        roundTrip(noise(2, 100, 16), 44_100, 16)
        roundTrip(noise(2, 5, 24), 48_000, 24)
    }

    @Test
    fun blockSizesAndRatesWithAndWithoutTheirOwnCodes() {
        val samples = Array(2) { ch -> sine(12_000, 44_100, 700.0 + 300 * ch, 16) }
        for (block in intArrayOf(192, 576, 1152, 4096, 4608, 1000, 300, 16)) roundTrip(samples, 44_100, 16, block)
        for (rate in intArrayOf(8_000, 11_025, 88_200, 176_400, 192_000, 11_127, 50_000, 384_000)) roundTrip(samples, rate, 16)
    }

    @Test
    fun wastedLowBitsRoundTrip() {
        // Sixteen-bit audio stored in a 24-bit file: eight low bits that are always zero.
        val samples = noise(2, 10_000, 16).map { channel -> IntArray(channel.size) { channel[it] shl 8 } }.toTypedArray()
        val encoded = roundTrip(samples, 44_100, 24)
        var wasted = Int.MAX_VALUE
        val info = FlacReader.streamInfo(encoded.bytes)
        FlacReader.decode(encoded.bytes, encoded.encoder.headerBytes.toInt(), encoded.bytes.size, info) { frame ->
            if (frame.wastedBits >= 0) wasted = minOf(wasted, frame.wastedBits)
            true
        }
        assertEquals(8, wasted)
    }

    @Test
    fun writesTagsAndCoverBeforeTheAudio() {
        val cover = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
        val encoded = encode(
            noise(2, 5_000, 16),
            44_100,
            16,
            comments = listOf("TITLE" to "Dança do verão", "TRACKNUMBER" to "3"),
            pictures = listOf(FlacEncoder.Picture("image/png", cover)),
        )
        val blocks = metadataBlocks(encoded.bytes)
        assertEquals(listOf(0, 4, 6, 1), blocks.map { it.first })
        val comment = String(blocks[1].second, Charsets.UTF_8)
        assertTrue(comment, comment.contains("TITLE=Dança do verão"))
        assertTrue(comment, comment.contains("TRACKNUMBER=3"))
        val picture = blocks[2].second
        assertEquals(3, u32(picture, 0))
        assertTrue(String(picture, Charsets.ISO_8859_1).contains("image/png"))
        assertArrayEquals(cover, picture.copyOfRange(picture.size - cover.size, picture.size))
        assertEquals(encoded.encoder.headerBytes.toInt(), 4 + blocks.sumOf { 4 + it.second.size })
        decode(encoded)
    }

    @Test
    fun rejectsSamplesWiderThanTheDepth() {
        val out = ByteArrayOutputStream()
        val encoder = FlacEncoder(out, 44_100, 1, 16)
        try {
            encoder.write(arrayOf(intArrayOf(40_000)), 1)
            fail("a 17-bit sample was accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    /** The metadata blocks after `fLaC` as (type, body). */
    private fun metadataBlocks(bytes: ByteArray): List<Pair<Int, ByteArray>> {
        assertEquals("fLaC", String(bytes, 0, 4, Charsets.ISO_8859_1))
        val out = ArrayList<Pair<Int, ByteArray>>()
        var pos = 4
        while (true) {
            val header = bytes[pos].toInt() and 0xFF
            val length = u24(bytes, pos + 1)
            out += (header and 0x7F) to bytes.copyOfRange(pos + 4, pos + 4 + length)
            pos += 4 + length
            if (header and 0x80 != 0) break
        }
        return out
    }

    private fun u16(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)

    private fun u24(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 16) or u16(b, p + 1)

    private fun u32(b: ByteArray, p: Int) = (u16(b, p) shl 16) or u16(b, p + 2)

    private fun <T> assertNotNullValue(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}

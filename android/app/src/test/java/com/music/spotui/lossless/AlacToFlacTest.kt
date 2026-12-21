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

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Converts ALAC in MP4 to FLAC with [AlacToFlac] and checks that the FLAC file decodes to exactly
 * the samples [AlacReader] decodes from the ALAC file, with the tags and cover carried over.
 */
class AlacToFlacTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/$name")) { "missing fixture $name" }.readBytes()

    private fun write(name: String, bytes: ByteArray): File = folder.newFile(name).also { it.writeBytes(bytes) }

    /** Every sample of [bytes] (ALAC in MP4) as [AlacReader] decodes it, one array per channel. */
    private fun alacSamples(bytes: ByteArray): Array<IntArray> {
        val config = requireNotNull(AlacReader.config(bytes))
        val channels = Array(config.channels) { ArrayList<Int>() }
        AlacReader.decode(bytes, 0, bytes.size, config) { frame ->
            for (ch in 0 until config.channels) for (i in 0 until frame.blockSize) channels[ch] += frame.samples[ch][i]
            true
        }
        return Array(config.channels) { channels[it].toIntArray() }
    }

    /** Every sample of the FLAC file [file], decoded with [FlacReader]. */
    private fun flacSamples(file: File): Array<IntArray> {
        val bytes = file.readBytes()
        val info = requireNotNull(FlacReader.streamInfo(bytes))
        val out = Array(info.channels) { IntArray(info.totalSamples.toInt()) }
        var filled = 0
        FlacReader.decode(bytes, 0, bytes.size, info) { frame ->
            for (ch in 0 until info.channels) System.arraycopy(frame.samples[ch], 0, out[ch], filled, frame.blockSize)
            filled += frame.blockSize
            true
        }
        assertEquals(info.totalSamples.toInt(), filled)
        return out
    }

    private fun convertAndCompare(alac: ByteArray, expected: Array<IntArray>, bits: Int): Pair<AlacToFlac.Result, File> {
        val source = write("in-${System.nanoTime()}.m4a", alac)
        val target = File(folder.root, "out-${System.nanoTime()}.flac")
        val result = requireNotNull(AlacToFlac.convert(source, target))
        val decoded = flacSamples(target)
        assertEquals(expected.size, decoded.size)
        for (ch in expected.indices) assertArrayEquals("channel $ch", expected[ch], decoded[ch])
        assertEquals(expected[0].size.toLong(), result.totalSamples)
        assertEquals(bits, result.bitsPerSample)
        assertArrayEquals(SyntheticAlac.md5(expected, bits), result.md5)
        assertNotNull(result.contentKey)
        return result to target
    }

    @Test
    fun convertsTheEncoderFixtureBitExactly() {
        val alac = fixture("tone_24_48_stereo_alac.m4a")
        val expected = alacSamples(alac)
        val (result, target) = convertAndCompare(alac, expected, 24)
        assertEquals(12_000L, result.totalSamples)
        assertEquals(48_000, result.sampleRate)
        // The same digest as AlacReaderTest.decodesEverySampleExactly.
        val digest = MessageDigest.getInstance("SHA-256")
        val decoded = flacSamples(target)
        for (i in 0 until decoded[0].size) for (ch in decoded.indices) {
            val v = decoded[ch][i]
            digest.update(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte()))
        }
        assertEquals(
            "28762912b48bd0ae2c16a6ed7fbbe8580e634d83a068b2493ddb2a133708a5d7",
            digest.digest().joinToString("") { "%02x".format(it) },
        )
        // The FLAC file passes the lossless check's reader like any other.
        val bytes = target.readBytes()
        val analysis = LosslessAnalysis.analyse(bytes, bytes.size, 0.0, 1.0)
        assertEquals(24, analysis.report?.bitsPerSample)
    }

    @Test
    fun convertsFragmentedFilesOfEveryShape() {
        val random = Random(11)
        val stereo24 = Array(2) { IntArray(4096 * 5 + 123) { random.nextInt(-(1 shl 23), 1 shl 23) } }
        convertAndCompare(SyntheticAlac.fragmented(stereo24, 48_000, 24), stereo24, 24)
        val mono16 = arrayOf(IntArray(10_000) { (sin(2 * PI * 440 * it / 44_100) * 30_000).roundToInt() })
        convertAndCompare(SyntheticAlac.fragmented(mono16, 44_100, 16, packetsPerFragment = 1), mono16, 16)
        val stereo20 = Array(2) { IntArray(9_000) { random.nextInt(-(1 shl 19), 1 shl 19) } }
        convertAndCompare(SyntheticAlac.fragmented(stereo20, 96_000, 20, maxBlock = 1024), stereo20, 20)
    }

    @Test
    fun convertsRegularFilesWithSampleTables() {
        val random = Random(5)
        val samples = Array(2) { IntArray(4096 * 6 + 1) { random.nextInt(-32_768, 32_768) } }
        convertAndCompare(SyntheticAlac.regular(samples, 44_100, 16, perChunk = 4), samples, 16)
    }

    @Test
    fun carriesTagsAndCoverOver() {
        val cover = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 9, 8, 7, 6)
        val samples = Array(2) { IntArray(5_000) { it % 300 - 150 } }
        val tags = SyntheticAlac.Tags(
            title = "Dança do verão",
            artist = "Artist",
            album = "Album",
            track = 3 to 12,
            isrc = "XX0000000001",
            cover = cover,
        )
        val (_, target) = convertAndCompare(SyntheticAlac.fragmented(samples, 44_100, 16, tags = tags), samples, 16)
        val text = String(target.readBytes(), Charsets.UTF_8)
        for (expected in listOf("TITLE=Dança do verão", "ARTIST=Artist", "ALBUM=Album", "TRACKNUMBER=3", "TRACKTOTAL=12", "ISRC=XX0000000001")) {
            assertTrue(expected, text.contains(expected))
        }
        val bytes = target.readBytes()
        assertTrue("cover", indexOf(bytes, cover) > 0)
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("image/png"))
    }

    @Test
    fun leavesFilesWithoutAlacAlone() {
        val flac = write("song.flac", fixture("tone_16_44_stereo.flac"))
        val target = File(folder.root, "none.flac")
        assertNull(AlacToFlac.convert(flac, target))
        assertFalse(target.exists() && target.length() > 0)
        assertFalse(AlacToFlac.isAlac(flac))
        assertTrue(AlacToFlac.isAlac(write("a.m4a", fixture("tone_24_48_stereo_alac.m4a"))))
    }

    @Test
    fun refusesDamagedOrTruncatedInput() {
        val samples = Array(2) { IntArray(4096 * 4) { it % 1000 } }
        val alac = SyntheticAlac.fragmented(samples, 44_100, 16, packetsPerFragment = 2)
        // Cut in the middle of the second fragment's audio.
        expectIOException(alac.copyOf(alac.size - 3_000))
        // A damaged packet: the first packet's element tag names an element ALAC audio never has.
        val damaged = fixture("tone_24_48_stereo_alac.m4a")
        val mdat = indexOf(damaged, "mdat".toByteArray()) + 4
        damaged[mdat] = 0x80.toByte()
        expectIOException(damaged)
    }

    @Test
    fun stopsWhenCancelled() {
        val samples = Array(2) { IntArray(4096 * 8) { it % 1000 } }
        val source = write("cancel.m4a", SyntheticAlac.fragmented(samples, 44_100, 16))
        var packets = 0
        try {
            AlacToFlac.convert(source, File(folder.root, "cancel.flac")) { ++packets > 3 }
            fail("the conversion did not stop")
        } catch (_: CancellationException) {
        }
    }

    /**
     * Prints how long a four-minute 24-bit, 48 kHz stereo song takes (noise-like audio, the
     * slowest case for both codecs). It writes about 140 MB of temporary files, so it runs only
     * when SPOTISHIT_BENCHMARKS=1 is set.
     */
    @Test
    fun measuresAFourMinuteTrack() {
        assumeTrue("1".equals(System.getenv("SPOTISHIT_BENCHMARKS")))
        val n = 48_000 * 240
        val random = Random(1)
        // Music-like rather than white: a random walk with a little noise, at about -10 dBFS.
        val samples = Array(2) {
            var value = 0.0
            IntArray(n) {
                value = value * 0.999 + random.nextDouble(-1.0, 1.0) * 60_000
                (value.coerceIn(-2_500_000.0, 2_500_000.0)).toInt() + random.nextInt(-64, 64)
            }
        }
        val source = write("long.m4a", SyntheticAlac.fragmented(samples, 48_000, 24, packetsPerFragment = 50))
        val target = File(folder.root, "long.flac")
        val started = System.nanoTime()
        val result = requireNotNull(AlacToFlac.convert(source, target))
        val ms = (System.nanoTime() - started) / 1_000_000
        println(
            "4 min 24/48 stereo: ALAC ${source.length() / 1024} KB -> FLAC ${result.bytes / 1024} KB; " +
                "encode ${result.encodeMs} ms, verify ${result.verifyMs} ms, total $ms ms",
        )

        // Compressed packets from FFmpeg's encoder: the fixture's fragment repeated for four minutes.
        val fixture = fixture("tone_24_48_stereo_alac.m4a")
        val moof = indexOf(fixture, "moof".toByteArray()) - 4
        val mfra = indexOf(fixture, "mfra".toByteArray()).let { if (it < 0) fixture.size else it - 4 }
        val fragment = fixture.copyOfRange(moof, mfra)
        val repeats = 240 * 48_000 / 12_000
        val long = java.io.ByteArrayOutputStream()
        long.write(fixture, 0, moof)
        repeat(repeats) { long.write(fragment) }
        val compressed = write("long-ffmpeg.m4a", long.toByteArray())
        val second = requireNotNull(AlacToFlac.convert(compressed, File(folder.root, "long-ffmpeg.flac")))
        assertEquals(repeats * 12_000L, second.totalSamples)
        println(
            "4 min 24/48 stereo, FFmpeg ALAC packets: ALAC ${compressed.length() / 1024} KB -> FLAC ${second.bytes / 1024} KB; " +
                "encode ${second.encodeMs} ms, verify ${second.verifyMs} ms",
        )
    }

    private fun expectIOException(bytes: ByteArray) {
        val source = write("bad-${System.nanoTime()}.m4a", bytes)
        try {
            AlacToFlac.convert(source, File(folder.root, "bad-${System.nanoTime()}.flac"))
            fail("damaged input was converted")
        } catch (_: IOException) {
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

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

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the ALAC reader against a small fragmented MP4 encoded by FFmpeg's ALAC encoder. */
class AlacReaderTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("lossless/$name")) { "missing fixture $name" }.readBytes()

    @Test
    fun readsConfigFromFragmentedMp4() {
        val bytes = fixture("tone_24_48_stereo_alac.m4a")
        val config = assertNotNullValue(AlacReader.config(bytes))
        assertEquals(4096, config.maxBlock)
        assertEquals(24, config.bits)
        assertEquals(2, config.channels)
        assertEquals(48_000, config.sampleRate)
        assertEquals(14, config.riceLimit)
        val info = assertNotNullValue(AlacReader.streamInfo(bytes))
        assertEquals(24, info.bitsPerSample)
        assertEquals(2, info.channels)
        assertEquals(48_000, info.sampleRate)
    }

    @Test
    fun decodesEverySampleExactly() {
        val bytes = fixture("tone_24_48_stereo_alac.m4a")
        val config = assertNotNullValue(AlacReader.config(bytes))
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0
        val width = (config.bits + 7) / 8
        val packet = ByteArray(width)
        AlacReader.decode(SlidingBytes.of(bytes), config) { frame ->
            assertEquals(config.sampleRate, frame.sampleRate)
            assertEquals(config.bits, frame.bitsPerSample)
            assertEquals(config.channels, frame.samples.size)
            for (i in 0 until frame.blockSize) {
                for (ch in 0 until config.channels) {
                    val value = frame.samples[ch][i]
                    for (b in 0 until width) packet[b] = (value shr (8 * b)).toByte()
                    digest.update(packet)
                }
            }
            total += frame.blockSize
            true
        }
        assertEquals(12_000, total)
        assertEquals(
            "28762912b48bd0ae2c16a6ed7fbbe8580e634d83a068b2493ddb2a133708a5d7",
            digest.digest().joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun decodesTheCompletePacketsOfATruncatedStream() {
        // The start of a stream as the playback cache holds it: cut in the middle of the audio.
        val bytes = fixture("tone_24_48_stereo_alac.m4a")
        val config = assertNotNullValue(AlacReader.config(bytes))
        val full = ArrayList<Int>()
        AlacReader.decode(SlidingBytes.of(bytes), config) { frame ->
            for (i in 0 until frame.blockSize) full += frame.samples[0][i]
            true
        }
        for (cut in intArrayOf(900, 5_000, 20_000, 30_000)) {
            val part = ArrayList<Int>()
            AlacReader.decode(SlidingBytes.of(bytes, cut), config) { frame ->
                for (i in 0 until frame.blockSize) part += frame.samples[0][i]
                true
            }
            assertTrue("cut at $cut gave ${part.size} samples", part.size < full.size)
            assertEquals(full.subList(0, part.size), part)
        }
    }

    @Test
    fun losslessAnalysisDecodesAlacFrames() {
        val bytes = fixture("tone_24_48_stereo_alac.m4a")
        val result = LosslessAnalysis.analyseAlac(SlidingBytes.of(bytes), AlacReader.config(bytes), AlacReader.streamInfo(bytes), maxSeconds = 1.0)
        val report = assertNotNullValue(result.report)
        assertEquals(48_000, report.sampleRate)
        assertEquals(24, report.bitsPerSample)
        assertEquals(2, report.channels)
        assertTrue(report.loudWindows > 0)
        assertTrue(report.seconds > 0.0)
    }

    private fun <T> assertNotNullValue(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}

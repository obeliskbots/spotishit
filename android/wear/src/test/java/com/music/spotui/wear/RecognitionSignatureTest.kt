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
package com.music.spotui.wear

import com.music.spotui.wear.shared.RecognitionSignature
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionSignatureTest {

    /**
     * Tone bursts of [hz]: 120 ms on in every second, for [seconds]. Peaks must stand out from the
     * same frequency about 0.7 s before and after, so the bursts are a second apart.
     */
    private fun bursts(hz: Double, seconds: Int): ShortArray {
        val rate = RecognitionSignature.SAMPLE_RATE
        return ShortArray(rate * seconds) { i ->
            val inCycle = i % rate
            val level = 9_000 + 1_500 * ((i / rate) % 3)
            if (inCycle < rate * 120 / 1000) (sin(2 * PI * hz * i / rate) * level).toInt().toShort() else 0
        }
    }

    @Test
    fun headerAndChecksumFollowTheFormat() {
        val signature = RecognitionSignature.of(bursts(1_000.0, 6))
        val bytes = signature.encode()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xcafe2580.toInt(), buffer.getInt(0))
        val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }.value.toInt()
        assertEquals(crc, buffer.getInt(4))
        assertEquals(bytes.size - 48, buffer.getInt(8))
        assertEquals(0x94119c00.toInt(), buffer.getInt(12))
        assertEquals(3 shl 27, buffer.getInt(28))
        assertEquals(6 * 16_000 + (16_000 * 0.24).toInt(), buffer.getInt(40))
        assertEquals((15 shl 19) + 0x40000, buffer.getInt(44))
        assertEquals(0x40000000, buffer.getInt(48))
        assertEquals(bytes.size - 48, buffer.getInt(52))
        assertEquals(6_000L, signature.durationMs)
    }

    @Test
    fun bandBlocksArePaddedAndPeaksSitAtTheTone() {
        val signature = RecognitionSignature.of(bursts(1_000.0, 6))
        assertTrue("expected peaks, got ${signature.peakCount}", signature.peakCount > 5)
        val bytes = signature.encode()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var at = 56
        var sawToneBand = false
        while (at < bytes.size) {
            val tag = buffer.getInt(at)
            val size = buffer.getInt(at + 4)
            val band = tag - 0x60030040
            assertTrue("band $band", band in 0..3)
            var p = at + 8
            val end = p + size
            while (p < end) {
                if (bytes[p].toInt() and 0xff == 0xff) {
                    p += 5
                    continue
                }
                val bin = buffer.getShort(p + 3).toInt() and 0xffff
                val hz = bin * (16_000.0 / 2 / 1024 / 64)
                if (band == 1) {
                    sawToneBand = true
                    assertTrue("peak at $hz Hz", abs(hz - 1_000.0) < 40.0)
                }
                p += 5
            }
            at = end + (4 - size % 4) % 4
        }
        assertEquals(bytes.size, at)
        assertTrue(sawToneBand)
    }

    @Test
    fun soundThatComesInPiecesGivesTheSameSignature() {
        val sound = bursts(1_000.0, 7)
        val listening = RecognitionSignature.Listening()
        for (piece in sound.asList().chunked(800)) {
            listening.add(piece.toShortArray())
            // An attempt in between takes nothing from the next one.
            if (listening.durationMs == 5_000L) assertArrayEquals(RecognitionSignature.of(sound, 5 * 16_000).encode(), listening.signature().encode())
        }
        assertArrayEquals(RecognitionSignature.of(sound).encode(), listening.signature().encode())
    }

    @Test
    fun silenceGivesAnEmptySignatureAndTheDataAddressIsBase64() {
        val signature = RecognitionSignature.of(ShortArray(16_000 * 3))
        assertEquals(0, signature.peakCount)
        val uri = signature.uri()
        assertTrue(uri.startsWith("data:audio/vnd.shazam.sig;base64,"))
        val decoded = Base64.getDecoder().decode(uri.substringAfter(","))
        assertEquals(signature.encode().size, decoded.size)
    }
}

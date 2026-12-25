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

package com.music.spotui.stream

import android.app.Application
import android.content.Context
import com.music.spotui.lossless.FlacReader
import com.music.spotui.lossless.LosslessAnalysis
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies that expired per-track preferences are removed, and that decoding FLAC in pieces gives
 * the same result as decoding it as a whole.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MemoryRetentionTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun protectedSpotifyPrunesExpiredTrackKeysAndKeepsFreshAndSettings() {
        val prefs = context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE)
        val now = 1_000_000_000L
        val ttl = 21_600_000L
        prefs.edit()
            .putBoolean("enabled", true)
            .putBoolean("first", true)
            .putLong("fallback_at_expiredTrack0000000000", now - ttl - 1_000L)
            .putLong("fallback_duration_expiredTrack0000000000", 180_000L)
            .putLong("fallback_at_freshTrack000000000000", now - 60_000L)
            .putLong("fallback_duration_freshTrack000000000000", 180_000L)
            .putLong("primary_failed_at_oldFail000000000000000", now - 10_000L)
            .putLong("primary_failed_until_oldFail000000000000000", now - 1_000L)
            .putLong("primary_failed_duration_oldFail000000000000000", 200_000L)
            .putLong("primary_failed_at_liveFail00000000000000", now - 10_000L)
            .putLong("primary_failed_until_liveFail00000000000000", now + 60_000L)
            .putLong("primary_failed_duration_liveFail00000000000000", 200_000L)
            .commit()

        val removed = ProtectedSpotify.pruneExpiredTrackKeys(prefs, now)
        assertEquals(5, removed)
        assertFalse(prefs.contains("fallback_at_expiredTrack0000000000"))
        assertFalse(prefs.contains("fallback_duration_expiredTrack0000000000"))
        assertFalse(prefs.contains("primary_failed_at_oldFail000000000000000"))
        assertFalse(prefs.contains("primary_failed_until_oldFail000000000000000"))
        assertFalse(prefs.contains("primary_failed_duration_oldFail000000000000000"))

        assertTrue(prefs.contains("fallback_at_freshTrack000000000000"))
        assertTrue(prefs.contains("fallback_duration_freshTrack000000000000"))
        assertTrue(prefs.contains("primary_failed_at_liveFail00000000000000"))
        assertTrue(prefs.contains("primary_failed_until_liveFail00000000000000"))
        assertTrue(prefs.contains("primary_failed_duration_liveFail00000000000000"))
        assertTrue(prefs.getBoolean("enabled", false))
        assertTrue(prefs.getBoolean("first", false))
    }

    @Test
    fun chunkedFlacDecodingMatchesWholeArrayDecodingAcrossChunkBoundaries() {
        val bytes = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("lossless/tone_24_96_stereo.flac"),
        ).readBytes()
        val info = requireNotNull(FlacReader.streamInfo(bytes))

        // Force multiple sliding-window shifts by feeding small chunks into a 48 KB buffer.
        val md5 = MessageDigest.getInstance("MD5")
        val width = (info.bitsPerSample + 7) / 8
        var cursor = 0
        var totalSamples = 0L
        FlacReader.decodeChunked(
            info = info,
            bufferBytes = 48 * 1024,
            tailReserveBytes = 24 * 1024,
            readNext = { dst, off, maxLen ->
                if (cursor >= bytes.size) -1
                else {
                    val take = minOf(maxLen, 7_000, bytes.size - cursor)
                    System.arraycopy(bytes, cursor, dst, off, take)
                    cursor += take
                    take
                }
            },
        ) { frame ->
            val out = ByteArray(frame.blockSize * info.channels * width)
            var p = 0
            for (i in 0 until frame.blockSize) {
                for (ch in 0 until info.channels) {
                    val v = frame.samples[ch][i]
                    for (b in 0 until width) out[p++] = (v shr (8 * b)).toByte()
                }
            }
            md5.update(out)
            totalSamples += frame.blockSize
            true
        }

        assertEquals(info.totalSamples, totalSamples)
        assertTrue("chunked FLAC samples must match stored MD5", md5.digest().contentEquals(info.md5))

        val whole = LosslessAnalysis.analyse(bytes, bytes.size, 0.0, 40.0, info)
        var pos = 0
        val chunked = LosslessAnalysis.analyseChunked(0.0, 40.0, info, readNext = { dst, off, maxLen ->
            if (pos >= bytes.size) -1
            else {
                val take = minOf(maxLen, 11_000, bytes.size - pos)
                System.arraycopy(bytes, pos, dst, off, take)
                pos += take
                take
            }
        })
        assertEquals(whole.verdict, chunked.verdict)
        assertEquals(whole.report?.sampleRate, chunked.report?.sampleRate)
        assertEquals(whole.report?.bitsPerSample, chunked.report?.bitsPerSample)
        assertEquals(whole.report?.usedBits, chunked.report?.usedBits)
        assertEquals(whole.report?.loudWindows, chunked.report?.loudWindows)
    }
}

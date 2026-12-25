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

import com.music.spotui.lossless.LosslessVerdict.Kind
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.stream.DownloadQualityRank.Facts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks how the best-quality download search ranks files.
 */
class DownloadQualityRankTest {
    private fun rank(lossless: Boolean, bits: Int, rate: Int, verdict: Kind?) =
        DownloadQualityRank.judge(Facts(lossless, bits, rate, verdict))

    @Test
    fun onlyAConfirmedHiResFileAtTheTopFormatEndsTheSearch() {
        assertTrue(rank(true, 24, 192_000, Kind.HIRES_VERIFIED).best)
        assertTrue(rank(true, 24, 176_400, Kind.HIRES_VERIFIED).best)
        assertFalse(rank(true, 24, 96_000, Kind.HIRES_VERIFIED).best)
        assertFalse(rank(true, 24, 192_000, Kind.UNSURE).best)
        assertFalse(rank(true, 24, 192_000, null).best)
        assertFalse(rank(true, 24, 192_000, Kind.UPSAMPLED).best)
    }

    @Test
    fun higherFormatsRankHigherAndLosslessBeatsCompressed() {
        val mp3 = rank(false, 0, 44_100, null).score
        val cd = rank(true, 16, 44_100, Kind.VERIFIED).score
        val hiRes = rank(true, 24, 96_000, Kind.HIRES_VERIFIED).score
        assertTrue(cd > mp3)
        assertTrue(hiRes > cd)
    }

    @Test
    fun filesTheCheckDoubtsRankByWhatTheyReallyHold() {
        val cd = rank(true, 16, 44_100, Kind.VERIFIED).score
        // Made from a lossy file: ranks with compressed audio, below a real CD-quality file.
        assertTrue(rank(true, 24, 96_000, Kind.LOSSY_SOURCE).score < cd)
        // Upsampled to 96 kHz: no better than its 44.1 kHz source at the same bit depth.
        assertFalse(rank(true, 16, 96_000, Kind.UPSAMPLED).score > cd)
        // A 24-bit file that uses only 16 bits ranks like a 16-bit file.
        assertFalse(rank(true, 24, 44_100, Kind.PADDED).score > cd)
    }

    /** Every lossless source sent its whole file, although most of them have the same one. */
    @Test
    fun aFileOfTheSameSizeCannotBeBetter() {
        fun outweighed(bits: Int, verdict: Kind?, lossless: Boolean = true) =
            DownloadQualityRank.outweighed(Facts(lossless, bits, 44_100, verdict), 1_000_000L)
        assertEquals("a 24-bit file is half as large again", 1_150_000L, outweighed(16, Kind.VERIFIED))
        assertEquals("a file at 48 kHz is nearly a tenth larger", 1_020_000L, outweighed(24, null))
        assertEquals(0L, outweighed(24, Kind.PADDED))
        assertEquals(0L, outweighed(16, Kind.LOSSY_SOURCE))
        assertEquals(0L, outweighed(0, null, lossless = false))
    }

    private fun outcome(file: File?, metadata: AudioMetadata) =
        DownloadOutcome(requestId = "r", providerId = "p", stagingFile = file, metadata = metadata)

    @Test
    fun aLosslessDownloadStopsAtTheFirstLosslessFileAndKeepsACompressedOneOnlyAsAFallback() {
        val flac = File.createTempFile("rank", ".flac").apply { writeBytes("fLaC".toByteArray() + ByteArray(60)); deleteOnExit() }
        val mp3 = File.createTempFile("rank", ".mp3").apply { writeBytes("ID3".toByteArray() + ByteArray(61)); deleteOnExit() }
        val lossless = DownloadQualityRank.firstLossless(outcome(flac, AudioMetadata(mimeType = "audio/flac")))!!
        val compressed = DownloadQualityRank.firstLossless(outcome(mp3, AudioMetadata()))!!
        assertTrue(lossless.best)
        assertFalse(compressed.best)
        assertTrue(lossless.score > compressed.score)
        assertNull(DownloadQualityRank.firstLossless(outcome(null, AudioMetadata())))
    }
}

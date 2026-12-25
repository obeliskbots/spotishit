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

package com.music.spotui.quality

import com.music.spotui.lossless.LosslessVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** The quality word Now Playing shows for what the player decodes. */
class QualityBadgesTest {
    private fun verdict(kind: LosslessVerdict.Kind) = LosslessVerdict(kind, "", "")

    @Test
    fun cdResolutionFlacIsLosslessAndHigherResolutionIsHiRes() {
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/flac", 16, 44_100, 0, "", null))
        assertEquals(QualityTier.HI_RES, QualityBadges.tier("audio/flac", 24, 48_000, 0, "", null))
        assertEquals(QualityTier.HI_RES, QualityBadges.tier("audio/alac", 16, 96_000, 0, "", null))
    }

    @Test
    fun anUnknownBitDepthTakesTheSourcesWord() {
        // ALAC from an extension at 48 kHz whose bit depth the player did not report.
        assertEquals(QualityTier.HI_RES, QualityBadges.tier("audio/alac", 0, 48_000, 0, "ALAC 24-bit · 48 kHz", null))
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/alac", 0, 44_100, 0, "ALAC 16-bit · 44.1 kHz", null))
        // A known depth is not overruled by the source's words.
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/alac", 16, 44_100, 0, "ALAC 24-bit · 48 kHz", null))
    }

    @Test
    fun lossyAudioIsHighOnlyAtTransparentBitratesAndNormalBelow() {
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/vorbis", 0, 44_100, 320, "", null))
        assertEquals(QualityTier.NORMAL, QualityBadges.tier("audio/vorbis", 0, 44_100, 160, "", null))
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/vorbis", 0, 44_100, 24, "", null))
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/opus", 0, 48_000, 160, "", null))
        assertEquals(QualityTier.NORMAL, QualityBadges.tier("audio/mp4a-latm", 0, 44_100, 128, "", null))
        // A 256 kbps file with a variable bitrate averages a little less.
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/mp4a-latm", 0, 44_100, 251, "", null))
        assertEquals(QualityTier.ATMOS, QualityBadges.tier("audio/eac3-joc", 0, 48_000, 768, "", null))
    }

    @Test
    fun aLossyFormatWithoutBitrateNeverClaimsLosslessFromTheSourceText() {
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/mpeg", 0, 44_100, 0, "FLAC 24-bit", null))
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/mpeg", 0, 44_100, 0, "320 kbps", null))
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/mp4a-latm", 0, 44_100, 0, "NoteBurner AAC 256 kbps", null))
        assertEquals(QualityTier.NORMAL, QualityBadges.tier("audio/mp4a-latm", 0, 44_100, 0, "Sidify AAC 128 kbps", null))
    }

    @Test
    fun theSourceTextDecidesWhileTheFormatIsUnknown() {
        assertEquals(QualityTier.HI_RES, QualityBadges.tier(null, 0, 0, 0, "FLAC 24-bit/96 kHz", null))
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier(null, 0, 0, 0, "Lossless FLAC", null))
        assertEquals(QualityTier.HIGH, QualityBadges.tier(null, 0, 0, 0, "Very high", null))
        assertEquals(QualityTier.NONE, QualityBadges.tier(null, 0, 0, 0, "Auto", null))
        assertEquals(QualityTier.NONE, QualityBadges.tier(null, 0, 0, 0, "Offline", null))
    }

    @Test
    fun theLosslessCheckCorrectsTheClaim() {
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/flac", 16, 44_100, 0, "", verdict(LosslessVerdict.Kind.LOSSY_SOURCE)))
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/flac", 24, 96_000, 0, "", verdict(LosslessVerdict.Kind.UPSAMPLED)))
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/flac", 24, 44_100, 0, "", verdict(LosslessVerdict.Kind.PADDED)))
        assertEquals(QualityTier.LOSSLESS, QualityBadges.tier("audio/flac", 16, 44_100, 0, "", verdict(LosslessVerdict.Kind.UNSURE)))
    }

    @Test
    fun decodedCopiesOfALossyStreamAreNeverLossless() {
        // Direct's replay copy is a PCM file until it is compressed; the player then reports raw audio.
        val direct = QualityBadges.isLossyStream("Direct", replayCopy = false, savedFromLossy = false)
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/raw", 16, 44_100, 1_411, "Cached", null, direct))
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/raw", 32, 48_000, 0, "", null, direct))
        // The live stream keeps the tier of its bitrate.
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/mp4a-latm", 0, 44_100, 256, "", null, direct))
        // The same copy shown as "Cached", and a FLAC file saved from the stream.
        assertEquals(true, QualityBadges.isLossyStream("Downloaded", replayCopy = true, savedFromLossy = false))
        assertEquals(true, QualityBadges.isLossyStream("Downloaded", replayCopy = false, savedFromLossy = true))
        // A lossless download and an extension's stream keep their tier.
        assertEquals(false, QualityBadges.isLossyStream("Downloaded", replayCopy = false, savedFromLossy = false))
        assertEquals(false, QualityBadges.isLossyStream("Monochrome", replayCopy = false, savedFromLossy = false))
    }

    @Test
    fun aFileMadeFromAHighBitrateLossyFileIsHighQuality() {
        fun lossy(cutoff: Int) = LosslessVerdict(LosslessVerdict.Kind.LOSSY_SOURCE, "", "", cutoffHz = cutoff)
        // A cut-off near 19 kHz is a high-bitrate encoder's; one near 16 kHz is a 128 kbps file's.
        assertEquals(QualityTier.HIGH, QualityBadges.tier("audio/flac", 16, 44_100, 0, "", lossy(19_000)))
        assertEquals(QualityTier.NONE, QualityBadges.tier("audio/flac", 16, 44_100, 0, "", lossy(16_000)))
        assertEquals(QualityMark.LOSSY, QualityBadges.mark(QualityTier.HIGH, lossy(19_000)))
    }

    @Test
    fun theCheckMarksVerifiedAndLossyAudio() {
        assertEquals(QualityMark.VERIFIED, QualityBadges.mark(QualityTier.LOSSLESS, verdict(LosslessVerdict.Kind.VERIFIED)))
        assertEquals(QualityMark.VERIFIED, QualityBadges.mark(QualityTier.HI_RES, verdict(LosslessVerdict.Kind.HIRES_VERIFIED)))
        assertEquals(QualityMark.NONE, QualityBadges.mark(QualityTier.LOSSLESS, null))
        assertEquals(QualityMark.NONE, QualityBadges.mark(QualityTier.LOSSLESS, verdict(LosslessVerdict.Kind.UNSURE)))
        assertEquals(QualityMark.NONE, QualityBadges.mark(QualityTier.HIGH, verdict(LosslessVerdict.Kind.VERIFIED)))
        assertEquals(QualityMark.LOSSY, QualityBadges.mark(QualityTier.NONE, verdict(LosslessVerdict.Kind.LOSSY_SOURCE)))
    }
}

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

import org.junit.Assert.assertEquals
import org.junit.Test

/** Reading the bit depth and sample rate of an ALAC stream from its decoder configuration. */
class PlaybackSourceLabelAlacTest {
    /** A 24-byte ALACSpecificConfig with [depth] bits per sample at [rate] Hz, two channels. */
    private fun config(depth: Int, rate: Int): ByteArray = ByteArray(24).also {
        it[3] = 0x10 // frame length 4096
        it[5] = depth.toByte()
        it[6] = 40
        it[7] = 10
        it[8] = 14
        it[9] = 2
        it[20] = (rate ushr 24).toByte()
        it[21] = (rate ushr 16).toByte()
        it[22] = (rate ushr 8).toByte()
        it[23] = rate.toByte()
    }

    @Test
    fun theConfigurationNamesDepthAndRate() {
        assertEquals(24, PlaybackSourceLabel.alacBits(config(24, 48_000)))
        assertEquals(48_000, PlaybackSourceLabel.alacRate(config(24, 48_000)))
        assertEquals(16, PlaybackSourceLabel.alacBits(config(16, 44_100)))
        assertEquals(192_000, PlaybackSourceLabel.alacRate(config(24, 192_000)))
    }

    @Test
    fun aMissingOrOddConfigurationGivesNothing() {
        assertEquals(0, PlaybackSourceLabel.alacBits(null))
        assertEquals(0, PlaybackSourceLabel.alacBits(ByteArray(10)))
        assertEquals(0, PlaybackSourceLabel.alacBits(config(7, 44_100)))
        assertEquals(0, PlaybackSourceLabel.alacRate(null))
    }
}

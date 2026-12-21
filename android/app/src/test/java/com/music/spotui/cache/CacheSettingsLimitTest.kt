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
package com.music.spotui.cache

import org.junit.Assert.assertEquals
import org.junit.Test

/** Host tests for the automatic cache limit chosen from the free space. */
class CacheSettingsLimitTest {

    private val gb = CacheSettings.GB
    private val mb = CacheSettings.MB

    private fun limit(totalGb: Long, freeMb: Long, usedMb: Long = 0L): Long =
        CacheSettings.automaticLimitBytes(CacheSettings.Volume(freeMb * mb, totalGb * gb), usedMb * mb)

    @Test
    fun reserveStaysBetweenOneAndThreeGigabytes() {
        assertEquals(1L * gb, CacheSettings.reserveBytes(CacheSettings.Volume(0L, 16L * gb)))
        assertEquals(2L * gb, CacheSettings.reserveBytes(CacheSettings.Volume(0L, 64L * gb)))
        assertEquals(3L * gb, CacheSettings.reserveBytes(CacheSettings.Volume(0L, 256L * gb)))
    }

    @Test
    fun roomyDeviceGetsFiveGigabytes() {
        assertEquals(5L * gb, limit(totalGb = 256, freeMb = 40_000))
        assertEquals(5L * gb, limit(totalGb = 128, freeMb = 8 * 1024))
    }

    @Test
    fun deviceWithoutFiveGigabytesFreeGetsTwo() {
        assertEquals(2L * gb, limit(totalGb = 128, freeMb = 6 * 1024))
        assertEquals(2L * gb, limit(totalGb = 32, freeMb = 3 * 1024))
    }

    @Test
    fun nearlyFullDeviceGoesBelowTwoGigabytes() {
        assertEquals(1L * gb, limit(totalGb = 32, freeMb = 2 * 1024))
        assertEquals(500L * mb, limit(totalGb = 16, freeMb = 1600))
        assertEquals(250L * mb, limit(totalGb = 16, freeMb = 1100))
        assertEquals(250L * mb, limit(totalGb = 16, freeMb = 100))
    }

    @Test
    fun cachedSongsCountAsRoomSoTheLimitDoesNotShrinkAsTheCacheFills() {
        // A 64 GB phone with 4.5 GB cached and 3 GB free keeps 5 GB.
        assertEquals(5L * gb, limit(totalGb = 64, freeMb = 3 * 1024, usedMb = 4608))
    }

    @Test
    fun limitsSavedInBinaryUnitsReadAsTheSizeThatWasChosen() {
        val gib = 1024L * 1024L * 1024L
        // "1 GB" saved by 2.1 was 1,073,741,824 bytes and showed as 1.1 GB.
        assertEquals(1L * gb, CacheSettings.decimalLimit(gib))
        assertEquals(20L * gb, CacheSettings.decimalLimit(20L * gib))
        assertEquals(250L * mb, CacheSettings.decimalLimit(256L * 1024L * 1024L))
        assertEquals(500L * mb, CacheSettings.decimalLimit(512L * 1024L * 1024L))
        // Decimal limits, including typed ones, stay as they are.
        assertEquals(1L * gb, CacheSettings.decimalLimit(1L * gb))
        assertEquals(750L * mb, CacheSettings.decimalLimit(750L * mb))
        assertEquals(4_000L * gb, CacheSettings.decimalLimit(4_000L * gb))
    }

    @Test
    fun typedLimitsAreRead() {
        assertEquals(750L * mb, CacheSettings.parseLimit("750", gigabytes = false))
        assertEquals(1500L * mb, CacheSettings.parseLimit("1.5", gigabytes = true))
        assertEquals(2500L * mb, CacheSettings.parseLimit("2,5 GB", gigabytes = false))
        assertEquals(800L * mb, CacheSettings.parseLimit(" 800mb ", gigabytes = true))
        assertEquals(1_000L * gb, CacheSettings.parseLimit("1t", gigabytes = false))
        assertEquals(1333L * mb, CacheSettings.parseLimit("1.3333", gigabytes = true))
        assertEquals(-1L, CacheSettings.parseLimit("", gigabytes = true))
        assertEquals(-1L, CacheSettings.parseLimit("0", gigabytes = true))
        assertEquals(-1L, CacheSettings.parseLimit("-3", gigabytes = true))
        assertEquals(-1L, CacheSettings.parseLimit("lots", gigabytes = true))
        assertEquals(-1L, CacheSettings.parseLimit("1.2.3", gigabytes = true))
    }

    @Test
    fun limitsAreShownExactly() {
        assertEquals("5 GB", CacheSettings.formatLimit(5L * gb))
        assertEquals("1.25 GB", CacheSettings.formatLimit(1250L * mb))
        assertEquals("12.5 GB", CacheSettings.formatLimit(12_500L * mb))
        assertEquals("750 MB", CacheSettings.formatLimit(750L * mb))
    }
}

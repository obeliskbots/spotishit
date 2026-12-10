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
    private val mb = 1024L * 1024L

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
        assertEquals(512L * mb, limit(totalGb = 16, freeMb = 1600))
        assertEquals(256L * mb, limit(totalGb = 16, freeMb = 1100))
        assertEquals(256L * mb, limit(totalGb = 16, freeMb = 100))
    }

    @Test
    fun cachedSongsCountAsRoomSoTheLimitDoesNotShrinkAsTheCacheFills() {
        // A 64 GB phone with 4.5 GB cached and 3 GB free keeps 5 GB.
        assertEquals(5L * gb, limit(totalGb = 64, freeMb = 3 * 1024, usedMb = 4608))
    }
}

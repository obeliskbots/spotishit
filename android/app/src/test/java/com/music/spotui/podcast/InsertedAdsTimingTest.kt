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
package com.music.spotui.podcast

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Checks the conversion between positions in a publisher file that carries inserted parts and the
 * catalog timing that transcripts and chapters use.
 */
class InsertedAdsTimingTest {
    // Two inserted parts: 30 s at 1:00 and 45 s at 5:00 of the file.
    private val ranges = listOf(300_000L..345_000L, 60_000L..90_000L)

    @Test
    fun positionsBeforeAnyInsertedPartAreUnchanged() {
        assertEquals(59_000L, InsertedAds.toCatalogMs(59_000L, ranges))
        assertEquals(59_000L, InsertedAds.toFileMs(59_000L, ranges))
    }

    @Test
    fun positionsAfterInsertedPartsLoseTheirLength() {
        assertEquals(100_000L, InsertedAds.toCatalogMs(130_000L, ranges))
        assertEquals(400_000L - 75_000L, InsertedAds.toCatalogMs(400_000L, ranges))
    }

    @Test
    fun aPositionInsideAnInsertedPartMapsToWhereItBegan() {
        assertEquals(60_000L, InsertedAds.toCatalogMs(75_000L, ranges))
        assertEquals(270_000L, InsertedAds.toCatalogMs(320_000L, ranges))
    }

    @Test
    fun catalogTimesSkipPastInsertedParts() {
        assertEquals(90_000L, InsertedAds.toFileMs(60_000L, ranges))
        assertEquals(130_000L, InsertedAds.toFileMs(100_000L, ranges))
        assertEquals(345_000L, InsertedAds.toFileMs(270_000L, ranges))
    }

    @Test
    fun conversionRoundTripsOutsideInsertedParts() {
        for (catalog in listOf(0L, 59_999L, 60_000L, 150_000L, 269_999L, 270_000L, 1_000_000L)) {
            assertEquals(catalog, InsertedAds.toCatalogMs(InsertedAds.toFileMs(catalog, ranges), ranges))
        }
    }

    @Test
    fun noRangesLeavesPositionsAlone() {
        assertEquals(12_345L, InsertedAds.toCatalogMs(12_345L, emptyList()))
        assertEquals(12_345L, InsertedAds.toFileMs(12_345L, emptyList()))
    }
}

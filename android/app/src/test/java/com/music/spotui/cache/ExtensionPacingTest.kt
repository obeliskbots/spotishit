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

import com.music.spotui.cache.ExtensionPacing.Urgency
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExtensionPacingTest {
    private var now = 1_000_000L

    @Before
    fun setUp() {
        ExtensionPacing.resetForTest()
        ExtensionPacing.clock = { now }
    }

    @After
    fun tearDown() {
        ExtensionPacing.resetForTest()
    }

    @Test
    fun songsOnScreenAreSpacedApartPerExtension() {
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.NEARBY))
        now += ExtensionPacing.NEARBY_GAP_MS - 1
        assertFalse(ExtensionPacing.tryStart("ak1ra", Urgency.NEARBY))
        // Another extension has its own spacing.
        assertTrue(ExtensionPacing.tryStart("cyan", Urgency.NEARBY))
        now += 1
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.NEARBY))
    }

    @Test
    fun theNextSongIsNeverHeldBack() {
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.FAR))
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.NEXT))
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.NEXT))
    }

    @Test
    fun aLongListSendsAtMostTheWindowLimit() {
        var started = 0
        // Forty minutes of offers every second: the window allows a dozen songs per ten minutes.
        repeat(40 * 60) {
            if (ExtensionPacing.tryStart("ak1ra", Urgency.NEARBY)) started++
            now += 1_000L
        }
        assertEquals(4 * ExtensionPacing.WINDOW_STARTS, started)
    }

    @Test
    fun queueSongsUseTheShortGapAndDoNotFillTheWindow() {
        repeat(30) {
            assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.QUEUE))
            now += ExtensionPacing.QUEUE_GAP_MS
        }
        now += ExtensionPacing.NEARBY_GAP_MS
        assertTrue(ExtensionPacing.tryStart("ak1ra", Urgency.NEARBY))
    }
}

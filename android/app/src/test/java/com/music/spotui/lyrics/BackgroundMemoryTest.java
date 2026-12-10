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
package com.music.spotui.lyrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Host tests for {@link BackgroundMemory}'s bounded follow-up reclaim scheduling and gating. */
public class BackgroundMemoryTest {

    @Test
    public void followUpSchedulesAdvanceThroughBoundedIncrementalDelays() {
        long[] screenOff = BackgroundMemoryPolicy.SCREEN_OFF_FOLLOWUP_DELAYS_MS;
        assertEquals(10_000L, BackgroundMemoryPolicy.nextCheckDelayMs(screenOff, 0));
        assertEquals(11_000L, BackgroundMemoryPolicy.nextCheckDelayMs(screenOff, 1));
        assertEquals(25_000L, BackgroundMemoryPolicy.nextCheckDelayMs(screenOff, 2));
        assertEquals(-1L, BackgroundMemoryPolicy.nextCheckDelayMs(screenOff, 3));

        long[] track = BackgroundMemoryPolicy.TRACK_FOLLOWUP_DELAYS_MS;
        assertEquals(9_000L, BackgroundMemoryPolicy.nextCheckDelayMs(track, 0));
        assertEquals(11_000L, BackgroundMemoryPolicy.nextCheckDelayMs(track, 1));
        assertEquals(12_000L, BackgroundMemoryPolicy.nextCheckDelayMs(track, 2));
        assertEquals(23_000L, BackgroundMemoryPolicy.nextCheckDelayMs(track, 3));
        assertEquals(-1L, BackgroundMemoryPolicy.nextCheckDelayMs(track, 4));
    }

    @Test
    public void dropCleanGatingRespectsStatePssLimitAndCooldown() {
        long overLimit = BackgroundMemoryPolicy.SCREEN_OFF_PSS_LIMIT_KIB + 1024L;
        long underLimit = BackgroundMemoryPolicy.SCREEN_OFF_PSS_LIMIT_KIB - 1024L;
        long cooldown = BackgroundMemoryPolicy.MIN_DROP_CLEAN_INTERVAL_MS;

        assertTrue(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, true, true, overLimit, 15_000L, 0L));
        assertTrue(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, true, true, overLimit, 25_000L, 15_000L));

        assertFalse(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(false, true, true, overLimit, 25_000L, 0L));
        assertFalse(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, false, true, overLimit, 25_000L, 0L));
        assertFalse(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, true, false, overLimit, 25_000L, 0L));
        assertFalse(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, true, true, underLimit, 25_000L, 0L));
        assertFalse(BackgroundMemoryPolicy.shouldRunScreenOffDropClean(true, true, true, overLimit, 15_000L + cooldown - 1L, 15_000L));
    }
}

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeTimingTest {
    @Test
    fun prepareWindowCoversResolutionAndFade() {
        assertEquals(30_000L, CrossfadeTiming.prepareWindow(0))
        assertEquals(30_000L, CrossfadeTiming.prepareWindow(1_000))
        assertEquals(30_000L, CrossfadeTiming.prepareWindow(5_000))
        assertEquals(45_000L, CrossfadeTiming.prepareWindow(20_000))
        assertEquals(CrossfadeTiming.MIN_PREPARE_WINDOW_MS, CrossfadeTiming.prepareWindow(-1_000))
    }

    @Test
    fun prepareStartsInsideTheWindowOnly() {
        assertFalse(CrossfadeTiming.shouldPrepare(0, 30_001, true))
        assertTrue(CrossfadeTiming.shouldPrepare(0, 30_000, true))
        assertTrue(CrossfadeTiming.shouldPrepare(0, 1, true))
        assertFalse(CrossfadeTiming.shouldPrepare(0, 0, true))
        assertFalse(CrossfadeTiming.shouldPrepare(0, -1, true))
        assertFalse(CrossfadeTiming.shouldPrepare(0, 10_000, false))
        assertTrue(CrossfadeTiming.shouldPrepare(5_000, 30_000, true))
        assertFalse(CrossfadeTiming.shouldPrepare(5_000, 30_001, true))
    }

    @Test
    fun zeroFadeIsCommittedByTheRequestPath() {
        assertFalse(CrossfadeTiming.shouldStart(0, 0, true, true))
        assertFalse(CrossfadeTiming.shouldStart(0, -10, true, false))
        assertFalse(CrossfadeTiming.shouldStart(0, 5_000, true, true))
    }

    @Test
    fun positiveFadeStartsOnlyInsideOverlapWhileOutgoingPlays() {
        assertFalse(CrossfadeTiming.shouldStart(1_000, 1_001, true, true))
        assertFalse(CrossfadeTiming.shouldStart(1_000, 500, false, true))
        assertFalse(CrossfadeTiming.shouldStart(1_000, 500, true, false))
        assertTrue(CrossfadeTiming.shouldStart(1_000, 500, true, true))
        assertTrue(CrossfadeTiming.shouldStart(5_000, 5_000, true, true))
    }

    @Test
    fun eagerStandbyPreparesEarlyAfterPlaybackSettles() {
        assertFalse(CrossfadeTiming.shouldPrepareStandby(0, 500L, 180_000L, true, true))
        assertTrue(CrossfadeTiming.shouldPrepareStandby(0, 1_500L, 180_000L, true, true))
        assertFalse(CrossfadeTiming.shouldPrepareStandby(0, 1_500L, 180_000L, true, false))
        assertTrue(CrossfadeTiming.shouldPrepareStandby(0, 1_500L, 25_000L, true, false))
        assertFalse(CrossfadeTiming.shouldPrepareStandby(0, 5_000L, 180_000L, false, true))
    }

    @Test
    fun immediateStandbyAdoptionNeverAbortsWhenOutgoingIsPausedOnSkip() {
        // Manual skip pauses outgoing player in STATE_READY (3) before calling start(fade = 0).
        assertFalse(CrossfadeTiming.shouldAbortFadeForPausedOutgoing(0, false, 3))
        assertFalse(CrossfadeTiming.shouldAbortFadeForPausedOutgoing(0, false, 4))
        // Multi-second overlap crossfade still aborts if user pauses outgoing before STATE_ENDED (4).
        assertTrue(CrossfadeTiming.shouldAbortFadeForPausedOutgoing(5_000, false, 3))
        assertFalse(CrossfadeTiming.shouldAbortFadeForPausedOutgoing(5_000, true, 3))
        assertFalse(CrossfadeTiming.shouldAbortFadeForPausedOutgoing(5_000, false, 4))
    }

    @Test
    fun nextPlayingDelaySleepsTowardNextBoundaryInsteadOfPollingEverySecond() {
        // Screen off (eagerStandby = false) far from end sleeps up to MAX_PLAYING_WAIT_MS.
        assertEquals(
            CrossfadeTiming.MAX_PLAYING_WAIT_MS,
            CrossfadeTiming.nextPlayingDelayMs(0, 10_000L, 180_000L, 45_000L, false, false, false),
        )
        // Screen on (eagerStandby = true) before 1.5s sleeps until eager threshold.
        assertEquals(
            1_000L,
            CrossfadeTiming.nextPlayingDelayMs(0, 500L, 180_000L, 45_000L, true, false, false),
        )
        // Once standby is ready with fade off, sleeps MAX_PLAYING_WAIT_MS instead of 100ms/1s ticks.
        assertEquals(
            CrossfadeTiming.MAX_PLAYING_WAIT_MS,
            CrossfadeTiming.nextPlayingDelayMs(0, 20_000L, 160_000L, 45_000L, true, true, true),
        )
        // With positive fade and ready standby, sleeps toward fade + 500ms, then switches to 25ms.
        assertEquals(
            4_500L,
            CrossfadeTiming.nextPlayingDelayMs(5_000, 170_000L, 10_000L, 45_000L, true, true, true),
        )
        assertEquals(
            25L,
            CrossfadeTiming.nextPlayingDelayMs(5_000, 174_600L, 5_400L, 45_000L, true, true, true),
        )
    }

    @Test
    fun aBlendEndsWhenTheListenerGoesBackOrRepeatsTheSong() {
        assertFalse(CrossfadeTiming.shouldAbortFadeForStayingOutgoing(12_000, 188_000, 188_000, false))
        assertFalse(CrossfadeTiming.shouldAbortFadeForStayingOutgoing(12_000, 188_000, 195_000, false))
        assertTrue(CrossfadeTiming.shouldAbortFadeForStayingOutgoing(12_000, 188_000, 0, false))
        assertTrue(CrossfadeTiming.shouldAbortFadeForStayingOutgoing(12_000, 188_000, 195_000, true))
        // A handover without a blend is never ended here.
        assertFalse(CrossfadeTiming.shouldAbortFadeForStayingOutgoing(0, 200_000, 0, true))
    }

    @Test
    fun aBlendIntoAShortSongTakesAtMostHalfOfIt() {
        assertEquals(4_000, CrossfadeTiming.fadeInto(12_000, 8_000))
        assertEquals(12_000, CrossfadeTiming.fadeInto(12_000, 180_000))
        assertEquals("an unknown length", 12_000, CrossfadeTiming.fadeInto(12_000, 0))
        assertEquals(12_000, CrossfadeTiming.fadeInto(12_000, androidx.media3.common.C.TIME_UNSET))
        assertEquals("blends off", 0, CrossfadeTiming.fadeInto(0, 8_000))
    }

    @Test
    fun aSongAtAnotherSpeedIsWaitedForByTheClock() {
        assertEquals(20_000L, CrossfadeTiming.clockTime(40_000L, 2f))
        assertEquals(80_000L, CrossfadeTiming.clockTime(40_000L, 0.5f))
        assertEquals(40_000L, CrossfadeTiming.clockTime(40_000L, 1f))
        assertEquals(24_000L, CrossfadeTiming.songTime(12_000L, 2f))
        assertEquals(6_000L, CrossfadeTiming.songTime(12_000L, 0.5f))
    }
}

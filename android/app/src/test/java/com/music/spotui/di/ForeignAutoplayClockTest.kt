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

package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Test

class ForeignAutoplayClockTest {
    private val none = ForeignAutoplayVerdict.NONE
    private val pause = ForeignAutoplayVerdict.PAUSE_PAGE
    private val report = ForeignAutoplayVerdict.REPORT_UNAVAILABLE

    /** One observation of a page that is on the requested route and has moved to a foreign item. */
    private fun ForeignAutoplayClock.foreign(now: Long, progress: Long = 0L, playing: Boolean) = observe(
        nowMs = now,
        progress = progress,
        foreignCurrent = true,
        foreignPlaying = playing,
        routeOnRequest = true,
        adHeld = false,
    )

    @Test
    fun aForeignItemThatIsPlayingIsPausedAtOnceAndReportedAfterTheGrace() {
        val clock = ForeignAutoplayClock()
        assertEquals(pause, clock.foreign(1000, playing = true))
        assertEquals(none, clock.foreign(1500, playing = true))
        assertEquals(none, clock.foreign(2999, playing = true))
        assertEquals(report, clock.foreign(3000, playing = true))
        assertEquals(none, clock.foreign(3500, playing = true))
    }

    @Test
    fun aForeignItemThatOnlyLoadsIsReportedWithoutAPause() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.foreign(1000, playing = false))
        assertEquals(none, clock.foreign(2999, playing = false))
        assertEquals(report, clock.foreign(3000, playing = false))
    }

    @Test
    fun aSwitchThatCompletesWithinTheGraceIsNotReported() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.foreign(1000, playing = false))
        assertEquals(none, clock.observe(1500, 0L, false, false, true, false))
        assertEquals(none, clock.foreign(9000, playing = false))
        assertEquals(none, clock.foreign(10999, playing = false))
        assertEquals(report, clock.foreign(11000, playing = false))
    }

    @Test
    fun aRequestThatProgressedIsNeverReported() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.observe(0, 0L, false, false, true, false))
        assertEquals(none, clock.observe(500, 1L, true, true, true, false))
        assertEquals(none, clock.observe(9000, 1L, true, true, true, false))
    }

    @Test
    fun progressAfterAForeignSightingCancelsTheReport() {
        val clock = ForeignAutoplayClock()
        assertEquals(pause, clock.foreign(1000, playing = true))
        assertEquals(none, clock.observe(2000, 1L, true, true, true, false))
        assertEquals(none, clock.observe(6000, 1L, true, true, true, false))
    }

    @Test
    fun aPageThatIsNotOnTheRequestedRouteIsLeftAlone() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.observe(1000, 0L, true, true, false, false))
        assertEquals(none, clock.observe(9000, 0L, true, true, false, false))
    }

    @Test
    fun anAdvertisementHoldIsNeverTreatedAsAnUnavailableTrack() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.observe(1000, 0L, true, true, true, true))
        assertEquals(none, clock.observe(9000, 0L, true, true, true, true))
    }

    @Test
    fun aRequestedItemThatIsCurrentIsNotForeign() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.observe(1000, 0L, false, true, true, false))
        assertEquals(none, clock.observe(9000, 0L, false, true, true, false))
    }

    @Test
    fun aTransientForeignSightingResetsWhenTheRequestedItemReturns() {
        val clock = ForeignAutoplayClock()
        assertEquals(pause, clock.foreign(1000, playing = true))
        assertEquals(none, clock.observe(2000, 0L, false, true, true, false))
        assertEquals(none, clock.foreign(2500, playing = true))
        assertEquals(none, clock.foreign(4499, playing = true))
        assertEquals(report, clock.foreign(4500, playing = true))
    }

    @Test
    fun resetStartsANewRequestWithANewBaselineAndANewReport() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.foreign(0, playing = false))
        assertEquals(report, clock.foreign(3000, playing = false))
        clock.reset()
        assertEquals(none, clock.foreign(10000, progress = 5L, playing = false))
        assertEquals(report, clock.foreign(13000, progress = 5L, playing = false))
    }

    @Test
    fun theGraceIsMeasuredFromTheFirstForeignSightingNotFromTheRequest() {
        val clock = ForeignAutoplayClock()
        assertEquals(none, clock.observe(0, 0L, false, false, true, false))
        assertEquals(none, clock.observe(5000, 0L, false, false, true, false))
        assertEquals(none, clock.foreign(6000, playing = false))
        assertEquals(none, clock.foreign(7999, playing = false))
        assertEquals(report, clock.foreign(8000, playing = false))
    }
}

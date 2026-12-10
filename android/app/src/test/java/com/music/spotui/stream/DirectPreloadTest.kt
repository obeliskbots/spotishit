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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPreloadTest {
    @Test
    fun offersOnlyNearTheTrackBoundary() {
        assertFalse(DirectPreload.withinWindow(0L))
        assertFalse(DirectPreload.withinWindow(-1L))
        assertFalse(DirectPreload.withinWindow(DirectPreload.WINDOW_MS + 1L))
        assertTrue(DirectPreload.withinWindow(DirectPreload.WINDOW_MS))
        assertTrue(DirectPreload.withinWindow(1L))
    }

    @Test
    fun repeatedOffersForOneTrackAreThrottled() {
        val now = 100_000L
        assertTrue(DirectPreload.mayOffer(now, "a", "", 0L))
        assertFalse(DirectPreload.mayOffer(now, "a", "a", now - 1L))
        assertFalse(DirectPreload.mayOffer(now, "a", "a", now - DirectPreload.TRACK_INTERVAL_MS + 1L))
        assertTrue(DirectPreload.mayOffer(now, "a", "a", now - DirectPreload.TRACK_INTERVAL_MS))
        // A different next row is not held back by the per-track interval, but the short global
        // interval still separates two preparations.
        assertTrue(DirectPreload.mayOffer(now, "b", "a", now - DirectPreload.MIN_INTERVAL_MS))
        assertFalse(DirectPreload.mayOffer(now, "b", "a", now - DirectPreload.MIN_INTERVAL_MS + 1L))
    }

    @Test
    fun eligibleNextTrackIsPrepared() {
        assertTrue(DirectPreload.canPrepare(DirectPreload.Candidate()))
    }

    @Test
    fun aLocalCopyRemovesTheNeedToPrepareDirect() {
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(downloaded = true)))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(directCached = true)))
    }

    @Test
    fun aPinnedOrSwitchedOffDirectIsNotPrepared() {
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(pinnedElsewhere = true)))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(directSwitchedOff = true)))
    }

    @Test
    fun settingsAndCooldownsBlockPreparation() {
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), preloadEnabled = false))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), protectedEnabled = false))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), offline = true))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), directBackoff = true))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), directPreparing = true))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(), bearerPresent = false))
    }

    @Test
    fun unusableCatalogRowsAreNotPrepared() {
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(trackId = "")))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(trackId = "not-a-track-id")))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(playable = false)))
        assertFalse(DirectPreload.canPrepare(DirectPreload.Candidate(durationMs = 0L)))
    }
}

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for native handoff and local-playback reassertion guards. */
class NativeHandoffGuardTest {

    @Test
    fun idleBrowserHandoffDoesNotReassertLocalPlayback() {
        val decision = NativeHandoffGuard.decision(
            browserEndWasGuarded = false,
            ownsPlayback = false,
            browserAudible = false,
            rawBrowserPlaying = false,
            hasActiveMediaSession = false,
            silenceCommanded = false,
        )
        assertFalse(decision.waitForBrowserTeardown)
        assertFalse(decision.reassertLocalPlayback)
        assertFalse(
            NativeHandoffGuard.shouldReassertLocalPlayback(
                reassertLocalPlayback = decision.reassertLocalPlayback,
                userPaused = false,
            ),
        )
    }

    @Test
    fun guardedBrowserHandoffReassertsOnlyWhileUserHasNotPaused() {
        val decision = NativeHandoffGuard.decision(
            browserEndWasGuarded = true,
            ownsPlayback = true,
            browserAudible = false,
            rawBrowserPlaying = false,
            hasActiveMediaSession = true,
            silenceCommanded = true,
        )
        assertTrue(decision.reassertLocalPlayback)
        assertTrue(
            NativeHandoffGuard.shouldReassertLocalPlayback(
                reassertLocalPlayback = decision.reassertLocalPlayback,
                userPaused = false,
            ),
        )
        assertFalse(
            NativeHandoffGuard.shouldReassertLocalPlayback(
                reassertLocalPlayback = decision.reassertLocalPlayback,
                userPaused = true,
            ),
        )
    }

    @Test
    fun reassertScheduleIsShortAndBounded() {
        assertEquals(listOf(250L, 500L), NativeHandoffGuard.REASSERT_DELAYS_MS)
        assertTrue(NativeHandoffGuard.REASSERT_DELAYS_MS.sum() <= 1000L)
    }
}

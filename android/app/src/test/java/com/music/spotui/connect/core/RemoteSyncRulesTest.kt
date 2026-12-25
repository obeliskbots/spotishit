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
package com.music.spotui.connect.core

import com.music.spotui.connect.protocol.TrackUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSyncRulesTest {

    @Test
    fun trackUri_extractTrackId_validatesBase62TrackUrisOnly() {
        assertEquals("3tbNLG96G6GNbNVhWJWjqR", TrackUri.extractTrackId("spotify:track:3tbNLG96G6GNbNVhWJWjqR"))
        assertNull(TrackUri.extractTrackId("spotify:episode:3tbNLG96G6GNbNVhWJWjqR"))
        assertNull(TrackUri.extractTrackId("spotify:track:bad"))
        assertNull(TrackUri.extractTrackId(null))
    }

    @Test
    fun focusLossGuard_spotifyGrabAndResumeAfterFocus() {
        assertTrue(FocusLossGuard.spotifyGrab(10_000L, 9_000L, 8_000L))
        assertTrue(FocusLossGuard.spotifyGrab(10_000L, 11_400L, 8_000L))
        assertFalse(FocusLossGuard.spotifyGrab(10_000L, 0L, 8_000L))
        assertFalse(FocusLossGuard.spotifyGrab(30_000L, 1_000L, 8_000L))

        assertTrue(FocusLossGuard.resumeAfterFocus(true, true, false, 60_000L))
        assertFalse(FocusLossGuard.resumeAfterFocus(false, true, false, 60_000L))
        assertFalse(FocusLossGuard.resumeAfterFocus(true, false, false, 60_000L))
        assertFalse(FocusLossGuard.resumeAfterFocus(true, true, true, 60_000L))
        assertFalse(FocusLossGuard.resumeAfterFocus(true, true, false, 1_000L))
    }

    @Test
    fun authRejectionGuard_waitsLongerWhileNewTokensAreRefused() {
        val guard = AuthRejectionGuard()
        var now = 10_000L
        // An expired token is replaced at once.
        assertEquals(0L, guard.pauseAfterRejection(now))
        assertEquals(0L, guard.pauseAfterRejection(now + 500L))

        var last = 0L
        repeat(10) {
            val pause = guard.pauseAfterRejection(now)
            assertTrue(pause > last || pause == ConnectStateMachine.MAX_BACKOFF_MS)
            last = pause
            now += pause
        }
        assertEquals(ConnectStateMachine.MAX_BACKOFF_MS, last)

        // A refusal long after the last one is an expired token again.
        assertEquals(0L, guard.pauseAfterRejection(now + AuthRejectionGuard.FORGET_AFTER_MS + 1L))
    }

    @Test
    fun focusLossGuard_evaluatesDelayAndCooldown() {
        val guard = FocusLossGuard()
        guard.onForeignClusterActivity(9_000L)
        guard.onAudioFocusLost(10_000L)

        // Too soon (< 1500 ms)
        assertFalse(guard.evaluateResume(10_500L, connectPlaying = true, otherAudioActive = false))
        // After 1500 ms delay
        assertTrue(guard.evaluateResume(12_000L, connectPlaying = true, otherAudioActive = false))

        // Within 30 s cooldown
        guard.onForeignClusterActivity(19_000L)
        guard.onAudioFocusLost(20_000L)
        assertFalse(guard.evaluateResume(22_000L, connectPlaying = true, otherAudioActive = false))

        // After 30 s cooldown elapses (> 42_000 ms)
        guard.onForeignClusterActivity(49_000L)
        guard.onAudioFocusLost(50_000L)
        assertTrue(guard.evaluateResume(52_000L, connectPlaying = true, otherAudioActive = false))
    }

    @Test
    fun takeoverGuard_respectsGraceWindows() {
        val own = setOf("local_dev", "hobs_123")
        assertFalse(TakeoverGuard.shouldPauseLocalOnClusterChange("local_dev", own, true, 5_000L, 1_000L))
        assertFalse(TakeoverGuard.shouldPauseLocalOnClusterChange("other_dev", own, true, 2_000L, 1_000L))
        assertTrue(TakeoverGuard.shouldPauseLocalOnClusterChange("other_dev", own, true, 3_000L, 1_000L))

        assertFalse(TakeoverGuard.shouldClearSelectedRemote("other", "remote_1", 10_000L, 13_000L))
        assertTrue(TakeoverGuard.shouldClearSelectedRemote("other", "remote_1", 10_000L, 15_500L))

        assertFalse(TakeoverGuard.shouldReleaseRemoteOnLocalResume(true, "remote_1", 10_000L, 14_000L))
        assertTrue(TakeoverGuard.shouldReleaseRemoteOnLocalResume(true, "remote_1", 10_000L, 16_000L))
    }
}

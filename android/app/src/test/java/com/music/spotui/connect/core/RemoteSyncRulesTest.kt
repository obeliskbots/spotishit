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

import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.TrackUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSyncRulesTest {

    @Test
    fun resyncTracker_insisted_matchesLegacyBehavior() {
        val resync = ResyncTracker()
        assertFalse(resync.insisted("aa", "aa", 0L))
        assertFalse(resync.insisted("ca", "d5", 1_000L))
        assertTrue(resync.insisted("ca", "d5", 2_000L))
        assertFalse(resync.insisted("ca", "d5", 3_000L))
        assertFalse(resync.insisted("cb", "d5", 4_000L))
        assertTrue(resync.insisted("cb", "d5", 5_000L))
        assertFalse(resync.insisted("cc", "d5", 10_000L))
        assertFalse(resync.insisted("cc", "d5", 80_000L))
        assertTrue(resync.insisted("cc", "d5", 90_000L))
        assertFalse(resync.insisted(null, "d5", 0L))
    }

    @Test
    fun resyncTracker_idle_acceptsOnlyWhenLocalIsEmptyAndPrevNonNull() {
        val prev = JsonCodec.obj("state_id" to "abc")
        assertFalse(ResyncTracker.idle(null, null))
        assertFalse(ResyncTracker.idle(null, ""))
        assertTrue(ResyncTracker.idle(prev, null))
        assertTrue(ResyncTracker.idle(prev, ""))
        assertFalse(ResyncTracker.idle(prev, "local_state"))
    }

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
    fun stateMachineNavigator_walksAdvanceChainAndChecksAlignment() {
        val id0 = "3tbNLG96G6GNbNVhWJWjqR"
        val id1 = "15MUjZR9tpmp3W4G7SKxuX"
        val id2 = "0iTDQYC3G9o12aQ3D9Btkv"
        val id3 = "5j8743Cg1GEDhe7cOEaj0Q"

        val machine = JsonCodec.obj(
            "tracks" to JsonCodec.arr(
                JsonCodec.obj("metadata" to JsonCodec.obj("uri" to "spotify:track:$id0")),
                JsonCodec.obj("uri" to "spotify:track:$id1"),
                JsonCodec.obj("uri" to "spotify:track:$id2"),
                JsonCodec.obj("uri" to "spotify:track:$id3"),
            ),
            "states" to JsonCodec.arr(
                JsonCodec.obj(
                    "track" to 0,
                    "transitions" to JsonCodec.obj("advance" to JsonCodec.obj("state_index" to 1)),
                ),
                JsonCodec.obj(
                    "track" to 1,
                    "transitions" to JsonCodec.obj("advance" to JsonCodec.obj("state_index" to 2)),
                ),
                JsonCodec.obj(
                    "track" to 2,
                    "transitions" to JsonCodec.obj("advance" to JsonCodec.obj("state_index" to 3)),
                ),
                JsonCodec.obj(
                    "track" to 3,
                    "transitions" to JsonCodec.obj("advance" to JsonCodec.obj("state_index" to 0)),
                ),
            ),
        )

        val chain = StateMachineNavigator.advanceChain(machine, id0, max = 3)
        assertEquals(listOf(id1, id2, id3), chain)

        assertFalse(
            StateMachineNavigator.queueNeedsAlignment(
                localQueueTrackIds = listOf(id0, id1, id2, id3),
                currentIndex = 0,
                currentTrackId = id0,
                wantedChain = chain,
            ),
        )
        assertTrue(
            StateMachineNavigator.queueNeedsAlignment(
                localQueueTrackIds = listOf(id0, id3),
                currentIndex = 0,
                currentTrackId = id0,
                wantedChain = chain,
            ),
        )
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

    @Test
    fun pendingTransferTracker_handlesSettleAndExpiry() {
        val tracker = PendingTransferTracker()
        val id = "3tbNLG96G6GNbNVhWJWjqR"
        tracker.begin(id, seekMs = 42_000L, paused = true, nowMs = 1_000L)

        // Still buffering on previous track -> wait
        assertNull(tracker.onSnapshot("other_track", isPlaying = true, positionMs = 0L, nowMs = 2_000L))
        assertTrue(tracker.hasPending)

        // Matched track at position 0 paused inside SETTLE_MS -> wait
        assertNull(tracker.onSnapshot(id, isPlaying = false, positionMs = 0L, nowMs = 5_000L))

        // Playing settled -> emits seek & pause adjustments
        val adjustment = tracker.onSnapshot(id, isPlaying = true, positionMs = 100L, nowMs = 6_000L)
        assertNotNull(adjustment)
        assertEquals(42_000L, adjustment?.seekPositionMs)
        assertTrue(adjustment?.pauseAfterStart == true)
        assertFalse(tracker.hasPending)

        // Expired transfer clears cleanly
        tracker.begin(id, seekMs = 0L, paused = false, nowMs = 10_000L)
        assertNull(tracker.onSnapshot(id, isPlaying = true, positionMs = 0L, nowMs = 31_000L))
        assertFalse(tracker.hasPending)
    }
}

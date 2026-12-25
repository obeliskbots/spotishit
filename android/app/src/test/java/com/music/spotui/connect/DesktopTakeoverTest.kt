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
package com.music.spotui.connect

import com.music.spotui.connect.protocol.JsonCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * While the account plays on a desktop, the phone must not call itself the active player: Spotify
 * apps send Play to the active device, so a phone that claims the slot with the song it holds
 * starts that song.
 */
class DesktopTakeoverTest {
    private val rig = ConnectTestRig()

    @After
    fun tearDown() = rig.close()

    private fun pauses() = rig.commands.count { it.commandType == ConnectCommandType.PAUSE }

    /** Only a device that starts to play after the phone knew that none did counts as beginning. */
    @Test
    fun aDesktopThatWasPlayingAllAlongDoesNotBegin() {
        fun update(activeId: String) {
            rig.clock += 1_000L
            rig.clusterUpdate(activeId)
        }
        rig.start()
        rig.clock = 3_000L
        update(rig.desktopId)
        assertFalse("found playing", rig.remote.last()!!.begins)
        rig.reconnect()
        assertFalse("found playing after a lost connection", rig.remote.last()!!.begins)

        rig.servicePlaying = false
        update(rig.desktopId)
        assertFalse(rig.remote.last()!!.begins)
        rig.servicePlaying = true
        update(rig.desktopId)
        assertTrue("paused before", rig.remote.last()!!.begins)
        update(rig.desktopId)
        assertFalse("it goes on", rig.remote.last()!!.begins)

        update(rig.phoneId)
        update(rig.desktopId)
        assertTrue("the phone played before", rig.remote.last()!!.begins)
    }

    /** The service sends every update as a protobuf message and again as JSON. */
    @Test
    fun anUpdateThatArrivesInTwoFormsIsHandledOnce() {
        rig.start()
        rig.clock = 3_000L
        rig.servicePlaying = false
        rig.clusterUpdateInBothForms(rig.desktopId)
        assertEquals(1, rig.remote.size)
        assertEquals("the log", 1, rig.coordinator.logsSnapshot().count { "Connect cluster reason=DEVICE_STATE_CHANGED" in it })

        rig.clock = 5_000L
        rig.servicePlaying = true
        rig.clusterUpdateInBothForms(rig.desktopId)
        assertEquals("a new update is handled", 2, rig.remote.size)
        assertTrue("it begins to play", rig.remote.last()!!.begins)
    }

    /** Updates that follow each other closely arrive mixed; the older one's second form does not bring it back. */
    @Test
    fun theSecondFormOfAnOlderUpdateDoesNotBringItBack() {
        rig.start()
        rig.clock = 3_000L
        rig.servicePlaying = false
        val secondForm = rig.clusterUpdateInBothForms(rig.desktopId, holdSecond = true)
        rig.servicePlaying = true
        rig.clusterUpdateInBothForms(rig.desktopId)
        rig.message(secondForm!!)
        assertTrue("the newer state stays", rig.remote.last()!!.player.playing)
    }

    @Test
    fun aRestoredPausedSongDoesNotMakeThePhoneTheActiveDevice() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.paused())
        Thread.sleep(500)
        rig.drain()
        assertFalse("a paused song is not playback: ${rig.puts}", rig.puts.any { it.active })
    }

    @Test
    fun aRestoredPausedSongDoesNotTakePlaybackBackFromTheDesktop() {
        rig.start()
        rig.clock = 3_000L
        rig.clusterUpdate(rig.desktopId)
        rig.clock = 6_000L
        rig.snapshot(rig.paused())
        Thread.sleep(500)
        rig.drain()
        assertFalse("the desktop plays: ${rig.puts}", rig.puts.any { it.active })
    }

    @Test
    fun afterATakeoverAnotherPausedSongDoesNotClaimAgain() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 8_000L
        rig.clusterUpdate(rig.desktopId)
        assertEquals(1, pauses())
        val before = rig.puts.size
        rig.clock = 9_000L
        rig.snapshot(rig.paused())
        rig.clock = 10_000L
        rig.snapshot(rig.paused(trackId = "1XUM96MfeyhUx68XzsGket"))
        Thread.sleep(500)
        rig.drain()
        assertFalse("the phone is still paused: ${rig.puts}", rig.puts.drop(before).any { it.active })
        assertEquals("Playback moved to another device", rig.coordinator.queryStatus().statusText)
    }

    @Test
    fun thePlayCountPageClosingWhilePausedDoesNotClaimForThePhone() {
        rig.start()
        rig.holds = true
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 4_000L
        rig.snapshot(rig.paused())
        val before = rig.puts.size
        // The page is closed after the song stayed paused.
        rig.clock = 40_000L
        rig.holds = false
        rig.coordinator.onMirrorChanged()
        Thread.sleep(500)
        rig.drain()
        assertFalse("nothing plays on the phone: ${rig.puts}", rig.puts.drop(before).any { it.active })
    }

    @Test
    fun aReconnectWhilePausedRegistersThePhoneAsInactive() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 5_000L
        rig.snapshot(rig.paused())
        Thread.sleep(500)
        rig.drain()
        val before = rig.puts.size
        rig.reconnect()
        rig.snapshot(rig.paused())
        Thread.sleep(500)
        rig.drain()
        assertTrue(rig.puts.size > before)
        assertFalse("a paused phone rejoins without claiming: ${rig.puts.drop(before)}", rig.puts.drop(before).any { it.active })
    }

    @Test
    fun aReconnectAfterTheDesktopTookOverPausesThePhone() {
        rig.start()
        rig.serviceActive = rig.phoneId
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.drain()
        // The connection is down when the desktop starts, so no update arrives.
        rig.serviceActive = rig.desktopId
        val before = rig.puts.size
        rig.reconnect()
        rig.snapshot(rig.playing(positionMs = 70_000L))
        assertFalse("the desktop plays now: ${rig.puts.drop(before)}", rig.puts.drop(before).any { it.active })
        assertEquals(1, pauses())
    }

    @Test
    fun aReconnectWhilePlayingClaimsAgainWhenNoOtherDevicePlays() {
        rig.start()
        rig.serviceActive = rig.phoneId
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.serviceActive = null
        val before = rig.puts.size
        rig.reconnect()
        assertTrue("the phone plays on", rig.await { rig.puts.drop(before).any { it.active } })
        assertEquals(0, pauses())
    }

    @Test
    fun aReconnectAfterATakeoverPausesThePhoneWhenItsFirstStateIsLost() {
        rig.start()
        rig.serviceActive = rig.phoneId
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.serviceActive = rig.desktopId
        rig.lostPuts = 1
        val before = rig.puts.size
        rig.reconnect()
        rig.snapshot(rig.playing(positionMs = 70_000L))
        assertFalse("the desktop plays now: ${rig.puts.drop(before)}", rig.puts.drop(before).any { it.active })
        assertEquals(1, pauses())
    }

    @Test
    fun aLostFirstStateDoesNotPauseThePhoneWhenNoOtherDevicePlays() {
        rig.start()
        rig.serviceActive = rig.phoneId
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.serviceActive = null
        rig.lostPuts = 1
        val before = rig.puts.size
        rig.reconnect()
        assertTrue("the phone plays on", rig.await { rig.puts.drop(before).any { it.active } })
        assertEquals(0, pauses())
    }

    @Test
    fun aPauseTheServiceDidNotReceiveIsSentAgain() {
        rig.start()
        rig.serviceActive = rig.phoneId
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 13_000L
        rig.lostPuts = 1
        val before = rig.puts.size
        rig.snapshot(rig.paused())
        rig.await { rig.lostPuts == 0 }
        rig.clock = 43_000L
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertEquals("the pause reaches the account with the next beat: ${rig.puts}", 1, rig.puts.size - before)
        rig.clock = 73_000L
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertEquals("a paused phone is quiet afterwards", 1, rig.puts.size - before)
    }

    @Test
    fun aTakeoverRightAfterTheLastStateIsNotForgotten() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.drain()
        // The desktop starts 0.5 s after the phone's last state.
        rig.clock = 3_500L
        rig.clusterUpdate(rig.desktopId)
        assertEquals("it may still be an answer from before that state", 0, pauses())
        rig.clock = 5_500L
        assertTrue("the takeover is looked at again", rig.await { pauses() == 1 })
        assertEquals("Playback moved to another device", rig.coordinator.queryStatus().statusText)
    }

    @Test
    fun aTakeoverIsAlsoKeptWhenTheAccountCannotBeRead() {
        rig.observerFails = true
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 3_500L
        rig.clusterUpdate(rig.desktopId)
        rig.clock = 5_500L
        assertTrue(rig.await { pauses() == 1 })
    }

    @Test
    fun anOldUpdateRightAfterTheListenersStartDoesNotPauseThePhone() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 3_300L
        rig.clusterUpdate(rig.desktopId)
        // The service took the phone's start after that update was written.
        rig.serviceActive = rig.phoneId
        rig.clock = 5_500L
        Thread.sleep(2_000)
        rig.drain()
        assertEquals(0, pauses())
    }

    @Test
    fun anAcceptedPlayIsReportedActiveWhileItsSongIsStillLoading() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.paused())
        val before = rig.puts.size
        rig.clock = 10_000L
        rig.command(playlistPlay(rig.desktopTrack))
        assertEquals(1, rig.plays.size)
        // The phone still holds the old song while the new one is looked up.
        rig.snapshot(rig.paused())
        assertTrue(rig.await { rig.puts.size > before })
        Thread.sleep(300)
        val sent = rig.puts.drop(before)
        assertFalse("the desktop was told the phone plays: $sent", sent.any { !it.active })
        assertEquals("spotify:track:${rig.desktopTrack}", sent.last().trackUri)
    }

    /** A song paused on a desktop can be resumed there, also after the play count page closed. */
    @Test
    fun aSongPausedFromTheDesktopStaysControllableWhenThePageCloses() {
        val page = "fedcba9876543210fedcba9876543210fedcba98"
        rig.start()
        rig.pageIds = setOf(page)
        rig.holds = true
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clusterUpdate(page)
        rig.coordinator.onMirrorFollow(ConnectCommand(ConnectCommandType.PAUSE))
        rig.clock = 6_000L
        rig.snapshot(rig.paused())
        val before = rig.puts.size
        rig.clock = 36_000L
        rig.holds = false
        rig.coordinator.onMirrorChanged()
        assertTrue(rig.await { rig.puts.drop(before).any { it.active } })
        assertEquals("spotify:track:${rig.oldTrack}", rig.puts.last().trackUri)
    }

    /** The page lets go because the desktop took over, and the phone hears of that first. */
    @Test
    fun thePageLettingGoAfterTheDesktopTookOverDoesNotClaimForThePhone() {
        val page = "fedcba9876543210fedcba9876543210fedcba98"
        rig.start()
        rig.pageIds = setOf(page)
        rig.holds = true
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clusterUpdate(page)
        rig.holds = false
        rig.clock = 3_400L
        rig.clusterUpdate(rig.desktopId)
        val before = rig.puts.size
        rig.clock = 8_000L
        rig.coordinator.onMirrorChanged()
        assertTrue(rig.await { pauses() == 1 })
        Thread.sleep(500)
        rig.drain()
        assertFalse("the desktop plays: ${rig.puts.drop(before)}", rig.puts.drop(before).any { it.active })
    }

    /** Play on the phone after a takeover brings playback back, as before. */
    @Test
    fun playOnThePhoneAfterATakeoverTakesPlaybackBack() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 8_000L
        rig.clusterUpdate(rig.desktopId)
        rig.clock = 9_000L
        rig.snapshot(rig.paused())
        val before = rig.puts.size
        rig.clock = 20_000L
        rig.snapshot(rig.playing())
        assertTrue(rig.await { rig.puts.drop(before).any { it.active } })
        // An update from before the phone's start does not pause it again.
        rig.clock = 20_300L
        rig.clusterUpdate(rig.desktopId)
        rig.serviceActive = rig.phoneId
        rig.clock = 23_000L
        Thread.sleep(1_800)
        rig.drain()
        assertEquals(1, pauses())
        assertEquals("Playing on Spotify as Spotishit", rig.coordinator.queryStatus().statusText)
    }

    /** The last song of the phone still plays for a moment when the takeover arrives at its end. */
    @Test
    fun theNextSongStartingAtATakeoverDoesNotTakePlaybackBack() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 8_000L
        rig.clusterUpdate(rig.desktopId)
        val before = rig.puts.size
        rig.clock = 8_300L
        rig.snapshot(rig.playing(trackId = "1XUM96MfeyhUx68XzsGket", positionMs = 200L))
        rig.clock = 9_000L
        rig.snapshot(rig.paused(trackId = "1XUM96MfeyhUx68XzsGket"))
        Thread.sleep(500)
        rig.drain()
        assertFalse(rig.puts.drop(before).any { it.active })
    }

    @Test
    fun aPhoneLeftPausedGivesTheActiveSlotUp() {
        rig.pausedReleaseMs = 200L
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        rig.clock = 5_000L
        rig.snapshot(rig.paused())
        assertTrue(rig.await { rig.puts.isNotEmpty() && !rig.puts.last().active })
        rig.clock = 6_000L
        rig.snapshot(rig.paused())
        Thread.sleep(500)
        rig.drain()
        assertFalse(rig.puts.last().active)
    }

    /** With no answer from the connection, a takeover cannot be heard, so playback is not claimed again. */
    @Test
    fun theRegularRefreshIsLeftOutWhileTheConnectionIsSilent() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        val before = rig.puts.size
        rig.clock = 60_000L
        rig.beat()
        assertEquals("nothing claims on a silent connection: ${rig.puts}", before, rig.puts.size)

        // Any message shows that the connection works, and the state is refreshed as usual.
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertTrue(rig.puts.size > before)
        assertTrue(rig.puts.last().active)
    }

    /** The state goes out with a ping, and only when it would be too old at the next one. */
    @Test
    fun aPlayingPhoneRenewsItsStateWithThePing() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing())
        val before = rig.puts.size
        rig.clock += 15_000L
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertEquals("the next beat is in time", before, rig.puts.size)

        rig.clock += 30_000L
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertEquals(before + 1, rig.puts.size)
        assertTrue(rig.puts.last().active)

        rig.snapshot(rig.paused())
        val paused = rig.puts.size
        rig.clock += 60_000L
        rig.message(JsonCodec.obj("type" to "pong"))
        rig.beat()
        assertEquals("a paused phone is not renewed", paused, rig.puts.size)
    }

    /** A transfer with nothing in it hands over what the desktop was playing. */
    @Test
    fun aBareTransferContinuesTheDesktopsSong() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.paused())
        rig.clusterUpdate(rig.desktopId)
        rig.clock = 10_000L
        rig.command(JsonCodec.obj("endpoint" to "transfer"))
        val transfer = rig.transfers.single()
        assertEquals("spotify:track:${rig.desktopTrack}", transfer.trackUri)
        assertEquals("the song moved on meanwhile", 12_000L, transfer.positionMs)
    }

    @Test
    fun aSongThatDoesNotStartIsNotReportedForever() {
        val rig = ConnectTestRig(pendingStartMs = 1_200L)
        try {
            rig.start()
            rig.clock = 3_000L
            rig.snapshot(rig.paused())
            rig.command(playlistPlay(rig.desktopTrack))
            assertTrue(rig.await { rig.puts.any { it.active } })
            assertTrue(rig.await { !rig.puts.last().active })
            assertEquals("Connected · Ready for Connect playback", rig.coordinator.queryStatus().statusText)
        } finally {
            rig.close()
        }
    }

    @Test
    fun shuffleAndRepeatSetTogetherAreBothApplied() {
        rig.start()
        rig.command(JsonCodec.obj("endpoint" to "set_options", "shuffling_context" to true, "repeating_context" to true, "repeating_track" to false))
        assertEquals(listOf(true), rig.shuffles.toList())
        assertEquals(listOf(ConnectRepeatMode.CONTEXT), rig.repeats.toList())
        assertTrue(rig.replies.last { it.contains("\"reply\"") }.contains("\"success\":true"))
    }

    @Test
    fun aSongAddedToTheQueueReachesThePlayer() {
        rig.start()
        rig.command(JsonCodec.obj("endpoint" to "add_to_queue", "track" to JsonCodec.obj("uri" to "spotify:track:${rig.desktopTrack}")))
        assertEquals(ConnectCommandType.ADD_TO_QUEUE, rig.commands.single().commandType)
        assertEquals(rig.desktopTrack, rig.commands.single().spotifyTrackId)
    }

    /** What the desktop plays is known from its first update, from the answer to a state, and gone with it. */
    @Test
    fun theDesktopsPlaybackIsHandedOn() {
        rig.serviceActive = rig.desktopId
        rig.start()
        val joined = rig.remote.last()!!
        assertEquals(rig.desktopId, joined.deviceId)
        assertEquals("spotify:track:${rig.desktopTrack}", joined.player.trackUri)
        assertTrue(joined.player.playing)

        rig.clusterUpdate(rig.desktopId)
        assertEquals("Desk", rig.remote.last()!!.deviceName)
        assertEquals("Computer", rig.remote.last()!!.deviceType)

        rig.servicePlaying = false
        rig.clusterUpdate(rig.desktopId)
        assertFalse(rig.remote.last()!!.player.playing)

        rig.clusterUpdate(rig.phoneId)
        assertEquals(null, rig.remote.last())
    }

    /** An update that was written before the answer to a state, and is read after it, does not undo it. */
    @Test
    fun anUpdateOlderThanTheLastAnswerIsLeftOut() {
        rig.start()
        rig.clock = 20_000L
        rig.serviceActive = rig.desktopId
        rig.servicePlaying = false
        rig.reconnect()
        assertFalse(rig.remote.last()!!.player.playing)

        rig.servicePlaying = true
        rig.serviceAheadMs = -3_000L
        rig.clusterUpdate(rig.desktopId)
        assertFalse("the desktop was paused since", rig.remote.last()!!.player.playing)

        rig.serviceAheadMs = 1_000L
        rig.clusterUpdate(rig.desktopId)
        assertTrue(rig.remote.last()!!.player.playing)
    }

    /** A song handed over with a position past its end starts from the beginning instead of being skipped. */
    @Test
    fun aPositionPastTheEndStartsTheSongFromTheBeginning() {
        assertEquals(90_000L, startPosition(90_000L, 200_000L))
        assertEquals(90_000L, startPosition(90_000L, 0L))
        assertEquals(0L, startPosition(200_000L, 200_000L))
        assertEquals(0L, startPosition(1_200L, 200_000L))
    }

    /** A phone whose clock is a minute off goes on where the desktop is, not a minute away from it. */
    @Test
    fun theDesktopsPositionIsReadInThePhonesClock() {
        rig.start()
        rig.serviceActive = rig.desktopId
        rig.stateAgeMs = 30_000L
        for (ahead in listOf(0L, 60_000L, -60_000L)) {
            rig.serviceAheadMs = ahead
            assertEquals("the service's clock is $ahead ms ahead", 35_000L, rig.coordinator.queryRemoteTrackPosition(rig.desktopTrack))
        }
    }

    @Test
    fun aCommandForTheDesktopNamesTheDesktop() {
        rig.start()
        assertTrue(rig.coordinator.controlRemote(rig.desktopId, "seek_to", mapOf("value" to 30_000L)).isSuccess)
        val (url, body) = rig.posts.single()
        assertTrue(url.endsWith("/player/command/from/hobs_${rig.phoneId}/to/${rig.desktopId}"))
        assertEquals("{\"command\":{\"endpoint\":\"seek_to\",\"value\":30000}}", body)
    }

    private fun playlistPlay(trackId: String) = JsonCodec.obj(
        "endpoint" to "play",
        "context" to JsonCodec.obj("uri" to "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
        "options" to JsonCodec.obj("skip_to" to JsonCodec.obj("track_uri" to "spotify:track:$trackId")),
    )
}

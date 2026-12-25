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

import com.music.spotui.connect.core.RemoteCommandParser
import com.music.spotui.connect.protocol.ConnectStateProto
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.ProtoReader
import com.music.spotui.connect.protocol.ProtoWriter
import com.music.spotui.connect.protocol.PutStateReason
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.connect.protocol.TransferState
import com.music.spotui.connect.protocol.WireField
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Podcast episodes in Spotify Connect: how the phone reports, receives and hands them over. */
class EpisodeConnectTest {
    private val rig = ConnectTestRig()
    private val id = "7makk4oTQel546B0PZlDM5"
    private val item = "episode:$id"
    private val uri = "spotify:episode:$id"
    private val show = "spotify:show:38bS44xjbVVZ3No3ByF1dJ"

    @After
    fun tearDown() = rig.close()

    @Test
    fun anItemIsASongOrAnEpisode() {
        assertEquals(item, TrackUri.itemId(uri))
        assertEquals(uri, TrackUri.itemUri(item))
        assertEquals(rig.oldTrack, TrackUri.itemId("spotify:track:${rig.oldTrack}"))
        assertEquals("spotify:track:${rig.oldTrack}", TrackUri.itemUri(rig.oldTrack))
        assertNull(TrackUri.itemId("spotify:episode:short"))
        assertNull(TrackUri.itemId(show))
        assertNull(TrackUri.itemUri("episode:"))
        assertNull(TrackUri.itemUri("local:$id"))
    }

    /** An episode that plays here makes the phone the active device and is named by its own address. */
    @Test
    fun anEpisodeThatPlaysHereIsReported() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.playing(item, 600_000L).copy(durationMs = 3_600_000L))
        assertTrue(rig.await { rig.puts.any { it.trackUri == uri } })
        assertTrue(rig.puts.last().active)
        val putsBefore = rig.puts.size
        rig.clock = 4_000L
        rig.snapshot(rig.paused(item, 601_000L).copy(durationMs = 3_600_000L))
        assertTrue("the pause is reported", rig.await { rig.puts.size > putsBefore })
        assertEquals(uri, rig.puts.last().trackUri)
    }

    /** The state names position, length, list and the songs and episodes around the one that plays. */
    @Test
    fun theStateListsEpisodesAmongSongs() {
        val snapshot = rig.playing(item, 600_000L).copy(
            durationMs = 3_600_000L,
            queueUris = listOf("spotify:track:${rig.oldTrack}", uri, "episode:${id.reversed()}", rig.desktopTrack, "local:x"),
            queueIndex = 1,
        )
        val bytes = ConnectStateProto.buildPutState(
            device = ConnectStateProto.DeviceDescriptor(rig.phoneId, "s", "Phone", "c", "1"),
            reason = PutStateReason.PLAYER_STATE_CHANGED,
            messageId = 1,
            nowMs = 5L,
            isActive = true,
            playerState = ConnectStateProto.ActivePlayerState(snapshot, item, "ab", show, 5L, 5L, 0L),
        )
        val state = ProtoReader.decodeFields(ProtoReader.findBytes(ProtoReader.findBytes(bytes, 2), 2))
        fun tracks(n: Int) = state.filterIsInstance<WireField.Bytes>().filter { it.number == n }.map { ProtoReader.findString(it.value, 1) }
        fun number(n: Int) = (state.first { it.number == n } as WireField.Varint).value
        assertEquals(listOf(uri), tracks(7))
        assertEquals(listOf("spotify:track:${rig.oldTrack}"), tracks(19))
        assertEquals(listOf("spotify:episode:${id.reversed()}", "spotify:track:${rig.desktopTrack}"), tracks(20))
        assertEquals(600_000L, number(10))
        assertEquals(3_600_000L, number(11))
        assertEquals("show", ProtoReader.findString((state.first { it.number == 5 } as WireField.Bytes).value, 1))
    }

    /** Tapping an episode of a show on another device starts that episode here, at its place. */
    @Test
    fun anEpisodePickedOnTheDesktopIsAccepted() {
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.paused())
        val before = rig.puts.size
        rig.clock = 10_000L
        rig.command(
            JsonCodec.obj(
                "endpoint" to "play",
                "context" to JsonCodec.obj("uri" to show, "url" to "context://$show"),
                "options" to JsonCodec.obj("skip_to" to JsonCodec.obj("track_uri" to uri), "seek_to" to 754_000L),
            ),
        )
        val play = rig.plays.single()
        assertEquals(uri, play.trackUri)
        assertEquals(show, play.contextUri)
        assertEquals(754_000L, play.positionMs)
        assertTrue("the phone is active with the episode", rig.await { rig.puts.drop(before).any { it.active && it.trackUri == uri } })
    }

    @Test
    fun anEpisodeAddedToTheQueueReachesThePlayer() {
        rig.start()
        rig.command(JsonCodec.obj("endpoint" to "add_to_queue", "track" to JsonCodec.obj("uri" to uri)))
        assertEquals(ConnectCommandType.ADD_TO_QUEUE, rig.commands.single().commandType)
        assertEquals(item, rig.commands.single().spotifyTrackId)
    }

    @Test
    fun aSkipToAnEpisodeInTheQueueNamesIt() {
        val command = RemoteCommandParser.mapEndpoint(
            "skip_next",
            JsonCodec.obj("track" to JsonCodec.obj("uri" to uri)),
            rig.playing().copy(queueUris = listOf("spotify:track:${rig.oldTrack}", uri)),
        )!!
        assertEquals(item, command.spotifyTrackId)
        assertEquals(1, command.queueIndex)
    }

    /** The 15 second buttons of another Spotify app, as a place or as a step from here. */
    @Test
    fun fifteenSecondsForwardAndBack() {
        fun seek(position: Long, vararg fields: Pair<String, Any?>) =
            RemoteCommandParser.mapEndpoint("seek_to", JsonCodec.obj(*fields), rig.playing(item, position))?.positionMs
        assertEquals(615_000L, seek(600_000L, "value" to 615_000L))
        assertEquals(615_000L, seek(600_000L, "value" to 15_000L, "relative" to "current"))
        assertEquals(585_000L, seek(600_000L, "value" to -15_000L, "relative" to "current"))
        assertEquals("not before the start", 0L, seek(6_000L, "value" to -15_000L, "relative" to "current"))
    }

    /** A transfer names the episode by its address; the bare id beside it could be any kind. */
    @Test
    fun anEpisodeHandedOverByAnotherDeviceIsRead() {
        fun entry(address: String) = ProtoWriter().string(1, address).bytes(3, ByteArray(16) { 7 })
        val state = ProtoWriter()
            .message(2, ProtoWriter().varint(1, 1_000L).varint(2, 754_000L).bool(4, true).message(5, entry(uri)))
            .message(
                3,
                ProtoWriter().message(
                    2,
                    ProtoWriter().string(1, show).message(5, ProtoWriter().message(4, entry(uri)).message(4, entry("spotify:track:${rig.oldTrack}"))),
                ),
            )
        val decoded = TransferState.decode(state.toByteArray(), 2_000L)!!
        assertEquals(item, decoded.trackId)
        assertEquals(754_000L, decoded.positionMs)
        assertEquals(show, decoded.contextUri)
        assertEquals(listOf(uri, "spotify:track:${rig.oldTrack}"), decoded.contextTracks)
        val command = RemoteCommandParser.mapEndpoint(
            "transfer",
            JsonCodec.obj("data" to java.util.Base64.getEncoder().encodeToString(state.toByteArray())),
        )!!
        assertEquals(uri, command.trackUri)
        assertEquals(item, command.spotifyTrackId)
    }

    /** "This phone" in another app's device list, without a playback in the command. */
    @Test
    fun aBareTransferContinuesTheDesktopsEpisode() {
        rig.desktopUri = uri
        rig.start()
        rig.clock = 3_000L
        rig.snapshot(rig.paused())
        rig.clusterUpdate(rig.desktopId)
        assertEquals(uri, rig.remote.last()!!.player.trackUri)
        rig.clock = 10_000L
        rig.command(JsonCodec.obj("endpoint" to "transfer"))
        val transfer = rig.transfers.single()
        assertEquals(uri, transfer.trackUri)
        assertEquals("the episode moved on meanwhile", 12_000L, transfer.positionMs)
    }

    /** From the phone's device list to the desktop, and where the desktop is when it comes back. */
    @Test
    fun theEpisodeIsHandedToTheDesktopAndBack() {
        rig.start()
        assertTrue(rig.coordinator.transferToRemote(rig.desktopId, item, 754_000L).isSuccess)
        val (url, body) = rig.posts.single()
        assertTrue(url.endsWith("/to/${rig.desktopId}"))
        assertTrue(body, body.contains("\"skip_to\":{\"track_uri\":\"$uri\"}"))
        assertTrue(body, body.contains("\"seek_to\":754000"))
        rig.desktopUri = uri
        rig.serviceActive = rig.desktopId
        rig.stateAgeMs = 30_000L
        assertEquals(35_000L, rig.coordinator.queryRemoteTrackPosition(item))
        assertEquals("another item has no place there", 0L, rig.coordinator.queryRemoteTrackPosition(rig.oldTrack))
    }
}

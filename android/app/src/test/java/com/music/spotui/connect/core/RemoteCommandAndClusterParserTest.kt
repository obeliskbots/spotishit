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

import com.music.spotui.connect.*
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.ProtoWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.GZIPOutputStream

class ConnectCommandAndClusterParserTest {

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    @Test
    fun parseDealerFrame_handlesConnectionAssignedAndLogout() {
        val connJson = JsonCodec.stringify(
            JsonCodec.obj(
                "type" to "message",
                "uri" to "hm://pusher/v1/connections/conn%2Fid%2B1",
                "headers" to JsonCodec.obj("Spotify-Connection-Id" to "conn%2Fid%2B2"),
            ),
        )
        val assigned = RemoteCommandParser.parseDealerFrame(connJson) as DealerFrame.ConnectionAssigned
        assertEquals("conn/id+2", assigned.connectionId)

        val logoutJson = JsonCodec.stringify(
            JsonCodec.obj(
                "type" to "message",
                "uri" to "hm://connect-state/v1/connect/logout",
            ),
        )
        assertTrue(RemoteCommandParser.parseDealerFrame(logoutJson) is DealerFrame.Logout)
    }

    @Test
    fun parseDealerFrame_unpacksCompressedRequestsAndMapsCommands() {
        val trackId = "3tbNLG96G6GNbNVhWJWjqR"
        val innerBody = JsonCodec.stringify(
            JsonCodec.obj(
                "sent_by_device_id" to "controller_xyz",
                "message_id" to 12,
                "command" to JsonCodec.obj(
                    "endpoint" to "seek_to",
                    "value" to 5_000L,
                    "relative" to "current",
                ),
            ),
        )
        val compressedB64 = Base64.getEncoder().encodeToString(gzip(innerBody.toByteArray(StandardCharsets.UTF_8)))
        val requestJson = JsonCodec.stringify(
            JsonCodec.obj(
                "type" to "request",
                "key" to "req-1",
                "payload" to JsonCodec.obj("compressed" to compressedB64),
            ),
        )

        val frame = RemoteCommandParser.parseDealerFrame(requestJson) as DealerFrame.Request
        assertEquals("req-1", frame.envelope.key)
        assertEquals("controller_xyz", frame.envelope.sentByDeviceId)
        assertEquals(12, frame.envelope.messageId)

        val snapshot = ConnectSnapshot(
            positionMs = 20_000L,
            queueUris = listOf("spotify:track:1111111111111111111111", "spotify:track:$trackId"),
        )
        val resolvedSeek = frame.envelope.resolveCommand(snapshot)
        assertEquals(ConnectCommandType.SEEK, resolvedSeek?.commandType)
        assertEquals(25_000L, resolvedSeek?.positionMs)

        // Test play with queue jump & seek_to
        val playCmd = RemoteCommandParser.mapEndpoint(
            endpoint = "play",
            command = JsonCodec.obj(
                "context" to JsonCodec.obj("uri" to "spotify:playlist:37i9dQZF1DX4EUmSCYymOa"),
                "options" to JsonCodec.obj(
                    "skip_to" to JsonCodec.obj("track_uri" to "spotify:track:$trackId"),
                    "seek_to" to 14_000L,
                    "initially_paused" to true,
                ),
            ),
            currentSnapshot = snapshot,
        )
        assertEquals(ConnectCommandType.PLAY, playCmd?.commandType)
        assertEquals("spotify:playlist:37i9dQZF1DX4EUmSCYymOa", playCmd?.contextUri)
        assertEquals(trackId, playCmd?.spotifyTrackId)
        assertEquals(1, playCmd?.queueIndex)
        assertEquals(14_000L, playCmd?.positionMs)
        assertTrue(playCmd?.boolValue == true)

        // Test transport & playback options
        assertEquals(
            ConnectCommandType.PAUSE,
            RemoteCommandParser.mapEndpoint("pause", JsonCodec.obj("endpoint" to "pause"))?.commandType,
        )
        assertEquals(
            ConnectCommandType.RESUME,
            RemoteCommandParser.mapEndpoint("resume", JsonCodec.obj("endpoint" to "resume"))?.commandType,
        )
        val shuffleCmd = RemoteCommandParser.mapEndpoint(
            "set_shuffling_context",
            JsonCodec.obj("value" to true),
        )
        assertEquals(ConnectCommandType.SET_SHUFFLE, shuffleCmd?.commandType)
        assertTrue(shuffleCmd?.boolValue == true)

        val repeatTrackCmd = RemoteCommandParser.mapEndpoint(
            "set_repeating_track",
            JsonCodec.obj("value" to true),
        )
        assertEquals(ConnectCommandType.SET_REPEAT, repeatTrackCmd?.commandType)
        assertEquals(ConnectRepeatMode.TRACK, repeatTrackCmd?.intValue)

        val transferCmd = RemoteCommandParser.mapEndpoint(
            "transfer",
            JsonCodec.obj("options" to JsonCodec.obj("restore_paused" to "pause")),
        )
        assertEquals(ConnectCommandType.TRANSFER, transferCmd?.commandType)
        assertTrue(transferCmd?.boolValue == true)

        val reply = JsonCodec.parseObjectOrNull(RemoteCommandParser.buildReplyJson("req-1", true))
        assertEquals("reply", reply?.optString("type"))
        assertEquals("req-1", reply?.optString("key"))
        assertEquals(true, reply?.optObject("payload")?.optBoolean("success"))
    }

    @Test
    fun clusterParser_handlesJsonGzipAndProtobufClusterDeltas() {
        val clusterJson = JsonCodec.obj(
            "update_reason" to "DEVICE_STATE_CHANGED",
            "devices_that_changed" to JsonCodec.arr("remote_a"),
            "cluster" to JsonCodec.obj(
                "active_device_id" to "remote_a",
                "device" to JsonCodec.obj(
                    "remote_a" to JsonCodec.obj("name" to "Living Room Speaker"),
                ),
            ),
        )
        val b64Gzip = Base64.getEncoder().encodeToString(
            gzip(JsonCodec.stringify(clusterJson).toByteArray(StandardCharsets.UTF_8)),
        )
        val gzipEnvelope = JsonCodec.obj(
            "headers" to JsonCodec.obj("Transfer-Encoding" to "gzip"),
            "payloads" to JsonCodec.arr(b64Gzip),
        )
        val parsedGzip = ClusterParser.parseDealerCluster(gzipEnvelope)
        assertNotNull(parsedGzip)
        assertEquals("remote_a", parsedGzip?.activeDeviceId)
        assertEquals("Living Room Speaker", parsedGzip?.deviceNames?.get("remote_a"))

        // Binary protobuf ClusterUpdate payload
        val deviceInfo = ProtoWriter().string(3, "Desktop")
        val mapEntry = ProtoWriter().string(1, "dev_1").message(2, deviceInfo)
        val clusterMsg = ProtoWriter().string(2, "dev_1").message(4, mapEntry)
        val updateProto = ProtoWriter().message(1, clusterMsg).varint(2, 3).string(4, "dev_1").toByteArray()
        val protoEnvelope = JsonCodec.obj(
            "payloads" to JsonCodec.arr(Base64.getEncoder().encodeToString(updateProto)),
        )
        val parsedProto = ClusterParser.parseDealerCluster(protoEnvelope)
        assertEquals("dev_1", parsedProto?.activeDeviceId)
        assertEquals("Desktop", parsedProto?.deviceNames?.get("dev_1"))
        assertEquals(listOf("dev_1"), parsedProto?.changedDeviceIds)
    }

    @Test
    fun clusterParser_filtersObserverSnapshotDevicesAndEstimatesPosition() {
        val trackId = "3tbNLG96G6GNbNVhWJWjqR"
        val observerJson = JsonCodec.obj(
            "active_device_id" to "remote_speaker",
            "player_state" to JsonCodec.obj(
                "is_playing" to true,
                "is_paused" to false,
                "position_as_of_timestamp" to 30_000L,
                "timestamp" to 1_000_000L,
                "track" to JsonCodec.obj("uri" to "spotify:track:$trackId"),
            ),
            "devices" to JsonCodec.obj(
                "own_device" to JsonCodec.obj("device_id" to "own_device", "name" to "Other"),
                "hobs_observer" to JsonCodec.obj("device_id" to "hobs_observer", "name" to "Obs"),
                "hidden_dev" to JsonCodec.obj(
                    "device_id" to "hidden_dev",
                    "name" to "Hidden",
                    "capabilities" to JsonCodec.obj("hidden" to true),
                ),
                "self_named" to JsonCodec.obj("device_id" to "self_named", "name" to "Spotishit"),
                "remote_speaker" to JsonCodec.obj(
                    "device_id" to "remote_speaker",
                    "name" to "Kitchen Speaker",
                    "device_type" to "SPEAKER",
                    "volume" to 32768,
                    "capabilities" to JsonCodec.obj("can_be_player" to true, "disable_volume" to false),
                ),
            ),
        )

        val snapshot = ClusterParser.parseObserverSnapshot(observerJson, ownDeviceIds = setOf("own_device"))
        assertEquals(1, snapshot.devices.size)
        val speaker = snapshot.devices.first()
        assertEquals("remote_speaker", speaker.deviceId)
        assertEquals("Kitchen Speaker", speaker.name)
        assertEquals("Speaker", speaker.deviceType)
        assertTrue(speaker.active)
        assertFalse(speaker.restricted)
        assertEquals(50, speaker.volumePercent)
        assertEquals(35_000L, snapshot.estimateTrackPositionMs(trackId, nowEpochMs = 1_005_000L))
        assertEquals(0L, snapshot.estimateTrackPositionMs("other_track_id", nowEpochMs = 1_005_000L))
    }

    private val songA = "spotify:track:3tbNLG96G6GNbNVhWJWjqR"
    private val songB = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    private val songC = "spotify:track:1XUM96MfeyhUx68XzsGket"
    private val list = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"

    /** A desktop names the picked row by its id or its place when the list's songs come with the command. */
    @Test
    fun aPickNamedByItsRowIsTheSongOfThatRow() {
        fun play(skipTo: Any) = RemoteCommandParser.mapEndpoint(
            "play",
            JsonCodec.obj(
                "endpoint" to "play",
                "context" to JsonCodec.obj(
                    "uri" to list,
                    "pages" to JsonCodec.arr(
                        JsonCodec.obj(
                            "tracks" to JsonCodec.arr(
                                JsonCodec.obj("uri" to songA, "uid" to "u1"),
                                JsonCodec.obj("uri" to songB, "uid" to "u2"),
                                JsonCodec.obj("uri" to songC, "uid" to "u3"),
                            ),
                        ),
                    ),
                ),
                "options" to JsonCodec.obj(
                    "skip_to" to skipTo,
                    "player_options_override" to JsonCodec.obj("shuffling_context" to true, "repeating_track" to true),
                ),
            ),
        )!!
        val byId = play(JsonCodec.obj("track_uid" to "u2"))
        assertEquals(songB, byId.trackUri)
        assertEquals(listOf(songA, songB, songC), byId.queueTrackUris)
        assertEquals(list, byId.contextUri)
        assertEquals(true, byId.shuffle)
        assertEquals(com.music.spotui.connect.ConnectRepeatMode.TRACK, byId.repeatMode)
        assertEquals(songC, play(JsonCodec.obj("track_index" to 2)).trackUri)
    }

    @Test
    fun aFileOnTheComputerKeepsItsPlaceInTheList() {
        val pick = RemoteCommandParser.mapEndpoint(
            "play",
            JsonCodec.obj(
                "endpoint" to "play",
                "context" to JsonCodec.obj(
                    "uri" to list,
                    "pages" to JsonCodec.arr(
                        JsonCodec.obj(
                            "tracks" to JsonCodec.arr(
                                JsonCodec.obj("uri" to songA),
                                JsonCodec.obj("uri" to "spotify:local:Artist:Album:Title:200"),
                                JsonCodec.obj("uri" to songB),
                                JsonCodec.obj("uri" to songC),
                            ),
                        ),
                    ),
                ),
                "options" to JsonCodec.obj("skip_to" to JsonCodec.obj("track_index" to 2)),
            ),
        )!!
        assertEquals(songB, pick.trackUri)
        assertEquals(listOf(songA, songB, songC), pick.queueTrackUris)
    }

    @Test
    fun optionsThatAreNotNamedStayAsTheyAre() {
        val shuffleOnly = RemoteCommandParser.mapEndpoint("set_options", JsonCodec.obj("endpoint" to "set_options", "shuffling_context" to false))!!
        assertEquals(false, shuffleOnly.shuffle)
        assertNull(shuffleOnly.repeatMode)
        assertNull(RemoteCommandParser.mapEndpoint("set_options", JsonCodec.obj("endpoint" to "set_options")))
    }

    /** What the active device plays, in the JSON form and in the binary form of the same state. */
    @Test
    fun theActiveDevicesPlaybackIsReadFromBothForms() {
        fun track(uri: String) = JsonCodec.obj("uri" to uri)
        val json = ClusterParser.parseDealerCluster(
            JsonCodec.obj(
                "payloads" to JsonCodec.arr(
                    JsonCodec.obj(
                        "update_reason" to "DEVICE_STATE_CHANGED",
                        "devices_that_changed" to JsonCodec.arr("desk"),
                        "cluster" to JsonCodec.obj(
                            "active_device_id" to "desk",
                            "server_timestamp_ms" to "1700000004000",
                            "player_state" to JsonCodec.obj(
                                "timestamp" to "1700000000000",
                                "context_uri" to list,
                                "track" to track(songB),
                                "position_as_of_timestamp" to "30000",
                                "duration" to "200000",
                                "is_playing" to true,
                                "options" to JsonCodec.obj("shuffling_context" to true),
                                "prev_tracks" to JsonCodec.arr(track(songA)),
                                "next_tracks" to JsonCodec.arr(track(songC), track("spotify:delimiter")),
                            ),
                            "device" to JsonCodec.obj("desk" to JsonCodec.obj("name" to "Desk", "device_type" to "COMPUTER")),
                        ),
                    ),
                ),
            ),
        )!!
        fun protoTrack(uri: String) = ProtoWriter().string(1, uri)
        val proto = ClusterParser.parseStateAnswer(
            ProtoWriter().string(2, "desk").message(
                3,
                ProtoWriter().varint(1, 1_700_000_000_000L).string(2, list).message(7, protoTrack(songB))
                    .varint(10, 30_000L).varint(11, 200_000L).bool(12, true)
                    .message(16, ProtoWriter().bool(1, true))
                    .message(19, protoTrack(songA)).message(20, protoTrack(songC)).message(20, protoTrack("spotify:delimiter")),
            ).message(4, ProtoWriter().string(1, "desk").message(2, ProtoWriter().string(3, "Desk").varint(7, 1L)))
                .varint(9, 1_700_000_004_000L).toByteArray(),
        )!!
        val expected = ClusterPlayer(songB, list, true, 30_000L, 1_700_000_000_000L, 200_000L, true, listOf(songA), listOf(songC))
        for (delta in listOf(json, proto)) {
            assertEquals("desk", delta.activeDeviceId)
            assertEquals(mapOf("desk" to "Desk"), delta.deviceNames)
            assertEquals(mapOf("desk" to "Computer"), delta.deviceTypes)
            assertEquals(expected, delta.player)
            assertEquals(1_700_000_004_000L, delta.serverTimeMs)
        }
        // This phone's clock is an hour behind; the song is still 4 s further than it was reported.
        val phoneNow = 1_700_000_004_000L - 3_600_000L
        assertEquals(34_000L, expected.inLocalTime(1_700_000_004_000L, phoneNow).positionAt(phoneNow))
        assertNull(ClusterParser.parseStateAnswer(ByteArray(0)))
    }

    /** Spotify leaves is_playing on while a song is paused. */
    @Test
    fun aPausedSongIsNotPlaying() {
        val answer = ClusterParser.parseStateAnswer(
            ProtoWriter().string(2, "desk").message(3, ProtoWriter().message(7, ProtoWriter().string(1, songA)).bool(12, true).bool(13, true)).toByteArray(),
        )!!
        assertEquals(false, answer.player!!.playing)
    }
}

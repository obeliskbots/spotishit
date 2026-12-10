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

    @Test
    fun clusterParser_parsesWebApiFallback() {
        val devicesJson = JsonCodec.obj(
            "devices" to JsonCodec.arr(
                JsonCodec.obj("id" to "own", "name" to "Phone", "type" to "Smartphone", "is_active" to false),
                JsonCodec.obj(
                    "id" to "tv_1",
                    "name" to "Living Room TV",
                    "type" to "TV",
                    "is_active" to true,
                    "is_restricted" to false,
                    "volume_percent" to 80,
                ),
            ),
        )
        val devices = ClusterParser.parseWebApiDevices(devicesJson, ownDeviceIds = setOf("own"))
        assertEquals(1, devices.size)
        assertEquals("tv_1", devices.first().deviceId)
        assertEquals("Tv", devices.first().deviceType)
        assertEquals(80, devices.first().volumePercent)

        val playerJson = JsonCodec.obj("device" to JsonCodec.obj("id" to "tv_1"))
        assertEquals("tv_1", ClusterParser.parseWebApiActiveDeviceId(playerJson))
        assertNull(ClusterParser.parseWebApiActiveDeviceId(JsonCodec.obj()))
    }
}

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
package com.music.spotui.connect.protocol

import com.music.spotui.connect.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoAndConnectStateTest {

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { index -> values[index].toByte() }

    @Test
    fun protoReader_decodeFields_matchesLegacyVectors() {
        val sample = bytes(0x0a, 0x03, 0x12, 0x01, 'a'.code, 0x10, 0x05, 0x22, 0x02, 'i'.code, 'd'.code)
        val fields = ProtoReader.decodeFields(sample)
        assertEquals(3, fields.size)
        assertEquals(1, fields[0].number)
        assertEquals(3, (fields[0] as WireField.Bytes).value.size)
        assertEquals(2, fields[1].number)
        assertEquals(5L, (fields[1] as WireField.Varint).value)
        assertEquals(4, fields[2].number)
        assertEquals("id", (fields[2] as WireField.Bytes).utf8())

        assertTrue(ProtoReader.decodeFields(bytes(0x0a, 0x09, 0x01)).isEmpty())
        assertTrue(ProtoReader.decodeFields(null).isEmpty())
    }

    @Test
    fun connectStateProto_roundTripsPutStateAndClusterResponse() {
        val descriptor = ConnectStateProto.DeviceDescriptor(
            deviceId = "0123456789abcdef0123456789abcdef01234567",
            sessionId = "fedcba9876543210fedcba9876543210",
            displayName = "Spotishit",
            clientId = "d8a5ed958d274c2e8ee717e6a4b0971d",
            softwareVersion = "1.0.0",
            deviceType = ConnectDeviceType.SMARTPHONE,
            manufacturer = "Google",
            model = "Pixel 7a",
        )
        val trackId = "3tbNLG96G6GNbNVhWJWjqR"
        val prevId = "15MUjZR9tpmp3W4G7SKxuX"
        val nextId = "0iTDQYC3G9o12aQ3D9Btkv"
        val snapshot = ConnectSnapshot(
            state = ConnectPlaybackState.PLAYING,
            spotifyTrackId = trackId,
            trackUri = "spotify:track:$trackId",
            positionMs = 45_000L,
            durationMs = 180_000L,
            shuffleEnabled = true,
            repeatMode = ConnectRepeatMode.CONTEXT,
            queueUris = listOf("spotify:track:$prevId", "spotify:track:$trackId", "spotify:track:$nextId"),
            queueIndex = 1,
        )
        val activeState = ConnectStateProto.ActivePlayerState(
            snapshot = snapshot,
            trackId = trackId,
            playbackIdHex = "00112233445566778899aabbccddeeff",
            contextUri = "spotify:playlist:37i9dQZF1DX4EUmSCYymOa",
            positionTimestampMs = 1_700_000_000_000L,
            activeSinceMs = 1_699_999_950_000L,
            totalPlayedMs = 45_000L,
        )

        val putBytes = ConnectStateProto.buildPutState(
            device = descriptor,
            reason = PutStateReason.PLAYER_STATE_CHANGED,
            messageId = 7,
            nowMs = 1_700_000_000_123L,
            isActive = true,
            playerState = activeState,
            lastCommandDeviceId = "remote_controller",
            lastCommandId = 99,
        )

        val topFields = ProtoReader.decodeFields(putBytes)
        val reason = topFields.filterIsInstance<WireField.Varint>().first { it.number == 5 }.value
        val msgId = topFields.filterIsInstance<WireField.Varint>().first { it.number == 6 }.value
        val activeFlag = topFields.filterIsInstance<WireField.Varint>().first { it.number == 4 }.value
        assertEquals(PutStateReason.PLAYER_STATE_CHANGED.wireValue.toLong(), reason)
        assertEquals(7L, msgId)
        assertEquals(1L, activeFlag)
        assertEquals("remote_controller", ProtoReader.findString(putBytes, 7))

        val putResponse = ProtoWriter().string(2, descriptor.deviceId).toByteArray()
        assertEquals(descriptor.deviceId, ConnectStateProto.parseActiveDeviceId(putResponse))
    }

    @Test
    fun jsonCodec_roundTripsNestedAndEscapedPayloads() {
        val original = JsonCodec.obj(
            "text" to "Hello \"world\"\nline2\\path",
            "count" to 42,
            "flag" to true,
            "list" to JsonCodec.arr("a", 2, false, null),
        )
        val encoded = JsonCodec.stringify(original)
        val decoded = JsonCodec.parseObjectOrNull(encoded)
        assertEquals("Hello \"world\"\nline2\\path", decoded?.optString("text"))
        assertEquals(42, decoded?.optInt("count"))
        assertEquals(true, decoded?.optBoolean("flag"))
        assertEquals(4, decoded?.optArray("list")?.size)
    }
}

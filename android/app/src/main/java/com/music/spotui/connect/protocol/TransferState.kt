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

import com.metrolist.spotify.SpotifyIds
import java.util.Base64

/**
 * The playback a Spotify Connect `transfer` command hands to this device.
 *
 * Desktop and mobile Spotify clients send the state of the device they are leaving as a base64
 * protobuf (`TransferState`) in the command's `data` field, not as JSON. Without reading it the
 * receiving device does not know which track to play or where, so it would resume whatever it
 * played last (GitHub issue 4). Only the parts this player uses are read.
 */
data class TransferState(
    /** The item id ([TrackUri.itemId]) of the song or episode. */
    val trackId: String?,
    val positionMs: Long,
    val paused: Boolean,
    val contextUri: String?,
    val shuffle: Boolean,
    val repeatContext: Boolean,
    val repeatTrack: Boolean,
    /** The songs of the list being handed over, as far as the command names them. */
    val contextTracks: List<String> = emptyList(),
) {
    companion object {
        // TransferState: 1 options, 2 playback, 3 current_session.
        // Playback: 1 timestamp (epoch ms), 2 position_as_of_timestamp, 4 is_paused, 5 current_track.
        // ContextTrack: 1 uri, 3 gid. Session: 2 context (1 uri, 5 pages; a page: 4 tracks).
        // Options: 1 shuffle, 2 repeat context, 3 repeat track.

        /** Decodes the base64 `data` of a transfer command; null when it holds no playback. */
        fun decode(base64: String?, nowMs: Long): TransferState? {
            if (base64.isNullOrBlank()) return null
            val bytes = runCatching { Base64.getMimeDecoder().decode(base64) }.getOrNull() ?: return null
            return decode(bytes, nowMs)
        }

        fun decode(bytes: ByteArray, nowMs: Long): TransferState? {
            val fields = ProtoReader.decodeFields(bytes)
            if (fields.isEmpty()) return null
            val options = bytesOf(fields, 1)
            val playback = bytesOf(fields, 2) ?: return null
            val session = bytesOf(fields, 3)

            val playbackFields = ProtoReader.decodeFields(playback)
            val timestamp = varintOf(playbackFields, 1) ?: 0L
            val position = (varintOf(playbackFields, 2) ?: 0L).coerceAtLeast(0L)
            val paused = (varintOf(playbackFields, 4) ?: 0L) != 0L
            val track = bytesOf(playbackFields, 5)
            val trackId = track?.let { trackIdOf(it) }

            // A playing track has moved on since the state was taken.
            val elapsed = if (!paused && timestamp > 0L) (nowMs - timestamp).coerceIn(0L, 60_000L) else 0L

            val context = session?.let { ProtoReader.findBytes(it, 2) }
            val contextUri = context
                ?.let { ProtoReader.findString(it, 1) }
                ?.takeIf { it.isNotBlank() }
            val contextTracks = messages(context, 5)
                .flatMap { page -> messages(page, 4) }
                .mapNotNull { TrackUri.itemUri(trackIdOf(it)) }

            val optionFields = ProtoReader.decodeFields(options)
            return TransferState(
                trackId = trackId,
                positionMs = position + elapsed,
                paused = paused,
                contextUri = contextUri,
                shuffle = (varintOf(optionFields, 1) ?: 0L) != 0L,
                repeatContext = (varintOf(optionFields, 2) ?: 0L) != 0L,
                repeatTrack = (varintOf(optionFields, 3) ?: 0L) != 0L,
                contextTracks = contextTracks,
            )
        }

        private fun trackIdOf(contextTrack: ByteArray): String? {
            val fields = ProtoReader.decodeFields(contextTrack)
            val uri = (fields.firstOrNull { it.number == 1 } as? WireField.Bytes)?.utf8()
            TrackUri.itemId(uri)?.let { return it }
            // The bare id does not say what it names; only a track is sent without its address.
            val gid = (fields.firstOrNull { it.number == 3 } as? WireField.Bytes)?.value
            return SpotifyIds.fromGid(gid)
        }

        private fun messages(message: ByteArray?, number: Int): List<ByteArray> =
            ProtoReader.decodeFields(message).filterIsInstance<WireField.Bytes>().filter { it.number == number }.map { it.value }

        private fun bytesOf(fields: List<WireField>, number: Int): ByteArray? =
            (fields.firstOrNull { it.number == number && it is WireField.Bytes } as? WireField.Bytes)?.value

        private fun varintOf(fields: List<WireField>, number: Int): Long? =
            (fields.firstOrNull { it.number == number && it is WireField.Varint } as? WireField.Varint)?.value
    }
}

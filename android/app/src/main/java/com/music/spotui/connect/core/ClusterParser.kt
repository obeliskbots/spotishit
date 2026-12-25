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

import com.music.spotui.connect.ConnectDevice
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.JsonValue
import com.music.spotui.connect.protocol.ProtoReader
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.connect.protocol.WireField
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToInt

data class ClusterDelta(
    val updateReason: String,
    val activeDeviceId: String?,
    val changedDeviceIds: List<String>,
    val deviceNames: Map<String, String>,
    /** The kind of each device ("Computer", "Speaker"), for the devices that name one. */
    val deviceTypes: Map<String, String> = emptyMap(),
    /** What the active device plays; null when the update does not say. */
    val player: ClusterPlayer? = null,
    /** The service's time of this state (epoch time), or 0. */
    val serverTimeMs: Long = 0L,
) {
    /**
     * Whether this is the update [other] in its second form: the service sends each one twice, as a
     * protobuf message and as JSON. Lists and names are left out, since the forms can write them
     * differently.
     */
    fun isSameUpdate(other: ClusterDelta): Boolean = serverTimeMs > 0L &&
        serverTimeMs == other.serverTimeMs && activeDeviceId == other.activeDeviceId &&
        changedDeviceIds == other.changedDeviceIds && player?.trackUri == other.player?.trackUri &&
        player?.playing == other.player?.playing && player?.positionMs == other.player?.positionMs
}

/**
 * What the account's active device plays, as the Connect cluster describes it: the song, the list
 * it comes from, its neighbours in play order and where it was at [timestampMs] (epoch time).
 */
data class ClusterPlayer(
    val trackUri: String?,
    val contextUri: String?,
    val playing: Boolean,
    val positionMs: Long,
    val timestampMs: Long,
    val durationMs: Long,
    val shuffle: Boolean = false,
    val previous: List<String> = emptyList(),
    val next: List<String> = emptyList(),
) {
    /**
     * The same playback with its time in this phone's clock. [serverNowMs] is the service's time of
     * the message (0 when it names none) and [nowEpochMs] this phone's time of its arrival; a phone
     * whose clock is off would otherwise show a wrong position.
     */
    fun inLocalTime(serverNowMs: Long, nowEpochMs: Long): ClusterPlayer =
        if (timestampMs <= 0L || serverNowMs < timestampMs) this else copy(timestampMs = nowEpochMs - (serverNowMs - timestampMs))

    /** The position at [nowEpochMs]; a paused song stays where it is. */
    fun positionAt(nowEpochMs: Long): Long {
        val moved = if (playing && timestampMs > 0L) (nowEpochMs - timestampMs).coerceAtLeast(0L) else 0L
        val position = positionMs + moved
        return if (durationMs > 0L) position.coerceAtMost(durationMs) else position
    }
}

data class ClusterSnapshot(
    val activeDeviceId: String?,
    val activePlaying: Boolean,
    val activeTrackUri: String?,
    val positionAsOfTimestampMs: Long,
    val timestampMs: Long,
    val devices: List<ConnectDevice>,
    /** What the active device plays; null when the answer does not say. */
    val player: ClusterPlayer? = null,
    /** The service's time of this answer (epoch time), or 0. */
    val serverTimeMs: Long = 0L,
) {
    /** The same state with its times in this phone's clock, as [ClusterPlayer.inLocalTime] does it. */
    fun inLocalTime(nowEpochMs: Long): ClusterSnapshot {
        val local = player?.inLocalTime(serverTimeMs, nowEpochMs) ?: return this
        return copy(timestampMs = local.timestampMs, player = local, serverTimeMs = 0L)
    }

    /** Where the active device is in the song or episode [itemId] ([TrackUri.itemId]); 0 when it plays another one. */
    fun estimateTrackPositionMs(itemId: String?, nowEpochMs: Long = System.currentTimeMillis()): Long {
        val uri = TrackUri.itemUri(itemId) ?: return 0L
        if (uri != activeTrackUri) return 0L
        if (!activePlaying || timestampMs <= 0L) return positionAsOfTimestampMs.coerceAtLeast(0L)
        val delta = (nowEpochMs - timestampMs).coerceAtLeast(0L)
        return (positionAsOfTimestampMs + delta).coerceAtLeast(0L)
    }
}

/**
 * Decodes Connect cluster notifications (JSON, Base64/Gzip JSON, or protobuf `ClusterUpdate`)
 * into [ClusterDelta], [ClusterSnapshot], and [ConnectDevice] lists.
 */
object ClusterParser {

    fun parseDealerCluster(root: JsonValue.Obj): ClusterDelta? {
        val payloads = root.optArray("payloads") ?: return null
        if (payloads.size == 0) return null
        val first = payloads.getOrNull(0) ?: return null

        var jsonUpdate: JsonValue.Obj? = null
        var protoBytes: ByteArray? = null

        if (first is JsonValue.Obj) {
            jsonUpdate = first
        } else {
            val rawString = payloads.optString(0)
            if (rawString.isEmpty()) return null
            var data = try {
                Base64.getMimeDecoder().decode(rawString)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val headers = root.optObject("headers")
            if (headers != null && "gzip".equals(headers.optString("Transfer-Encoding"), ignoreCase = true)) {
                data = try {
                    ConnectHttpClient.gunzip(data)
                } catch (_: Throwable) {
                    return null
                }
            }
            if (data.isNotEmpty() && data[0] == '{'.code.toByte()) {
                jsonUpdate = JsonCodec.parseObjectOrNull(String(data, StandardCharsets.UTF_8))
            } else {
                protoBytes = data
            }
        }

        if (jsonUpdate != null) {
            val reason = jsonUpdate.optString("update_reason")
            val changedList = ArrayList<String>()
            val changedArr = jsonUpdate.optArray("devices_that_changed")
            if (changedArr != null) {
                for (i in 0 until changedArr.size) {
                    val id = changedArr.optString(i)
                    if (id.isNotEmpty()) changedList.add(id)
                }
            }
            val clusterObj = jsonUpdate.optObject("cluster")
            val activeId = clusterObj?.optStringOrNull("active_device_id")?.takeIf { it.isNotEmpty() }
            val names = LinkedHashMap<String, String>()
            val types = LinkedHashMap<String, String>()
            val devicesMap = clusterObj?.optObject("devices") ?: clusterObj?.optObject("device")
            if (devicesMap != null) {
                for ((key, value) in devicesMap.fields) {
                    val info = value as? JsonValue.Obj ?: continue
                    names[key] = info.optString("name")
                    info.optString("device_type").takeIf { it.isNotEmpty() }?.let { types[key] = normalizeDeviceType(it) }
                }
            }
            return ClusterDelta(
                updateReason = reason,
                activeDeviceId = activeId,
                changedDeviceIds = changedList,
                deviceNames = names,
                deviceTypes = types,
                player = parsePlayer(clusterObj?.optObject("player_state")),
                serverTimeMs = clusterObj?.optLong("server_timestamp_ms", 0L) ?: 0L,
            )
        }

        val proto = protoBytes ?: return null
        return parseProtoClusterUpdate(proto)
    }

    fun parseObserverSnapshot(
        root: JsonValue.Obj,
        ownDeviceIds: Set<String> = emptySet(),
    ): ClusterSnapshot {
        val activeId = root.optStringOrNull("active_device_id")?.takeIf { it.isNotEmpty() }
        val playerState = root.optObject("player_state")
        val isPlaying = playerState != null &&
            playerState.optBoolean("is_playing", false) &&
            !playerState.optBoolean("is_paused", false)
        val trackUri = playerState?.optObject("track")?.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
        val posMs = playerState?.optLong("position_as_of_timestamp", 0L)?.coerceAtLeast(0L) ?: 0L
        val tsMs = playerState?.optLong("timestamp", 0L)?.coerceAtLeast(0L) ?: 0L

        val devicesOut = ArrayList<ConnectDevice>()
        val deviceMap = root.optObject("devices")
        if (deviceMap != null) {
            for ((key, value) in deviceMap.fields) {
                val info = value as? JsonValue.Obj ?: continue
                val id = info.optString("device_id", key).ifEmpty { key }
                if (isOwnOrHiddenDevice(id = id, info = info, ownDeviceIds = ownDeviceIds)) {
                    continue
                }
                val name = info.optString("name")
                if (name.isEmpty() || name.lowercase(Locale.ROOT).startsWith("spotishit")) {
                    continue
                }
                val capabilities = info.optObject("capabilities")
                val restricted = capabilities != null &&
                    capabilities.optBoolean("disable_volume", false) &&
                    !capabilities.optBoolean("is_controllable", true)
                val disableVolume = capabilities?.optBoolean("disable_volume", false) ?: false
                val volumePercent = if (info.has("volume") && !info.isNull("volume")) {
                    ((info.optInt("volume", 0) * 100f) / 65535f).roundToInt().coerceIn(0, 100)
                } else {
                    -1
                }
                devicesOut.add(
                    ConnectDevice(
                        deviceId = id,
                        name = name,
                        deviceType = normalizeDeviceType(info.optString("device_type", "Speaker")),
                        active = key == activeId || id == activeId,
                        restricted = restricted,
                        volumePercent = volumePercent,
                        supportsVolume = !disableVolume,
                    ),
                )
            }
        }
        return ClusterSnapshot(
            activeDeviceId = activeId,
            activePlaying = isPlaying,
            activeTrackUri = trackUri,
            positionAsOfTimestampMs = posMs,
            timestampMs = tsMs,
            devices = devicesOut,
            player = parsePlayer(playerState),
            serverTimeMs = root.optLong("server_timestamp_ms", 0L),
        )
    }

    /**
     * Reads the cluster that Spotify answers a device state with (a protobuf `Cluster`); null when
     * the answer holds none.
     */
    fun parseStateAnswer(body: ByteArray?): ClusterDelta? {
        if (body == null || body.isEmpty()) return null
        return parseProtoCluster(body, reason = "", changed = emptyList())
    }

    private fun parsePlayer(state: JsonValue.Obj?): ClusterPlayer? {
        if (state == null) return null
        val options = state.optObject("options")
        return ClusterPlayer(
            trackUri = state.optObject("track")?.optStringOrNull("uri")?.takeIf { it.isNotEmpty() },
            contextUri = state.optStringOrNull("context_uri")?.takeIf { it.isNotEmpty() },
            // is_playing stays true while the song is paused; is_paused tells the two apart.
            playing = state.optBoolean("is_playing", false) && !state.optBoolean("is_paused", false),
            positionMs = state.optLong("position_as_of_timestamp", 0L).coerceAtLeast(0L),
            timestampMs = state.optLong("timestamp", 0L).coerceAtLeast(0L),
            durationMs = state.optLong("duration", 0L).coerceAtLeast(0L),
            shuffle = options?.optBoolean("shuffling_context", false) ?: false,
            previous = trackUris(state.optArray("prev_tracks")),
            next = trackUris(state.optArray("next_tracks")),
        )
    }

    private fun trackUris(tracks: JsonValue.Arr?): List<String> =
        tracks?.items.orEmpty().mapNotNull { item ->
            (item as? JsonValue.Obj)?.optStringOrNull("uri")?.takeIf { TrackUri.itemId(it) != null }
        }

    private fun parseProtoClusterUpdate(proto: ByteArray): ClusterDelta {
        var reason = ""
        var clusterFieldBytes: ByteArray? = null
        val changed = ArrayList<String>()

        for (field in ProtoReader.decodeFields(proto)) {
            when (field) {
                is WireField.Bytes -> when (field.number) {
                    1 -> clusterFieldBytes = field.value
                    4 -> changed.add(field.utf8())
                }
                is WireField.Varint -> if (field.number == 2) {
                    reason = updateReasonName(field.value)
                }
            }
        }
        return parseProtoCluster(clusterFieldBytes, reason, changed)
    }

    /** `Cluster`: 2 active_device_id, 3 player_state, 4 devices (id to device info), 9 server_timestamp_ms. */
    private fun parseProtoCluster(cluster: ByteArray?, reason: String, changed: List<String>): ClusterDelta {
        var activeId: String? = null
        var player: ClusterPlayer? = null
        val names = LinkedHashMap<String, String>()
        val types = LinkedHashMap<String, String>()
        var serverTime = 0L
        for (field in ProtoReader.decodeFields(cluster)) {
            if (field is WireField.Varint && field.number == 9) serverTime = field.value
            if (field !is WireField.Bytes) continue
            when (field.number) {
                2 -> activeId = field.utf8().takeIf { it.isNotEmpty() }
                3 -> player = parseProtoPlayer(field.value)
                4 -> {
                    var deviceKey: String? = null
                    var deviceName = ""
                    var deviceType = ""
                    for (entry in ProtoReader.decodeFields(field.value)) {
                        if (entry !is WireField.Bytes) continue
                        if (entry.number == 1) {
                            deviceKey = entry.utf8()
                        } else if (entry.number == 2) {
                            for (info in ProtoReader.decodeFields(entry.value)) {
                                if (info is WireField.Bytes && info.number == 3) deviceName = info.utf8()
                                if (info is WireField.Varint && info.number == 7) deviceType = deviceTypeName(info.value)
                            }
                        }
                    }
                    if (deviceKey != null) {
                        names[deviceKey] = deviceName
                        if (deviceType.isNotEmpty()) types[deviceKey] = deviceType
                    }
                }
            }
        }
        return ClusterDelta(
            updateReason = reason,
            activeDeviceId = activeId,
            changedDeviceIds = changed,
            deviceNames = names,
            deviceTypes = types,
            player = player,
            serverTimeMs = serverTime,
        )
    }

    /**
     * `PlayerState`: 1 timestamp, 2 context_uri, 7 track, 10 position_as_of_timestamp, 11 duration,
     * 12 is_playing, 13 is_paused, 16 options (1 shuffle), 19 prev_tracks, 20 next_tracks. A track
     * names its URI in field 1.
     */
    private fun parseProtoPlayer(state: ByteArray): ClusterPlayer {
        val fields = ProtoReader.decodeFields(state)
        fun number(n: Int): Long = (fields.firstOrNull { it.number == n && it is WireField.Varint } as? WireField.Varint)?.value ?: 0L
        fun bytes(n: Int): ByteArray? = (fields.firstOrNull { it.number == n && it is WireField.Bytes } as? WireField.Bytes)?.value
        fun uris(n: Int): List<String> = fields.filterIsInstance<WireField.Bytes>().filter { it.number == n }
            .mapNotNull { ProtoReader.findString(it.value, 1)?.takeIf { uri -> TrackUri.itemId(uri) != null } }
        val shuffle = ProtoReader.decodeFields(bytes(16)).any { it is WireField.Varint && it.number == 1 && it.value != 0L }
        return ClusterPlayer(
            trackUri = ProtoReader.findString(bytes(7), 1)?.takeIf { it.isNotEmpty() },
            contextUri = bytes(2)?.let { String(it, StandardCharsets.UTF_8) }?.takeIf { it.isNotEmpty() },
            playing = number(12) != 0L && number(13) == 0L,
            positionMs = number(10).coerceAtLeast(0L),
            timestampMs = number(1).coerceAtLeast(0L),
            durationMs = number(11).coerceAtLeast(0L),
            shuffle = shuffle,
            previous = uris(19),
            next = uris(20),
        )
    }

    /** The JSON form's name of an update reason number; the number itself for reasons not seen yet. */
    private fun updateReasonName(value: Long): String = when (value) {
        2L -> "DEVICE_STATE_CHANGED"
        3L -> "NEW_DEVICE_APPEARED"
        else -> value.toString()
    }

    /** The name of a device kind number; empty for kinds this player shows as a speaker. */
    private fun deviceTypeName(value: Long): String = when (value) {
        1L -> "Computer"
        2L -> "Tablet"
        3L -> "Smartphone"
        4L -> "Speaker"
        5L -> "Tv"
        else -> ""
    }

    private fun isOwnOrHiddenDevice(
        id: String,
        info: JsonValue.Obj,
        ownDeviceIds: Set<String>,
    ): Boolean {
        if (id.isEmpty() || id.startsWith("hobs_") || id in ownDeviceIds) return true
        val capabilities = info.optObject("capabilities") ?: return false
        if (capabilities.optBoolean("hidden", false)) return true
        if (capabilities.has("can_be_player") && !capabilities.optBoolean("can_be_player", true)) return true
        return false
    }

    private fun normalizeDeviceType(raw: String): String {
        val clean = raw.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return "Speaker"
        return clean.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }
}

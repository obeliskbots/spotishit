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

package com.music.spotui.tvsync

import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Playback state of a paired TV as reported to the phone. */
data class TvRemoteState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUri: String = "",
    val spotifyTrackId: String = "",
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    /** Shuffle mode: "off", "shuffle" or "smart_shuffle"; empty from TVs that do not report it. */
    val shuffleMode: String = "",
    /** Repeat mode: a [com.music.spotui.di.TrackRepeat] name; empty from TVs that do not report it. */
    val repeatMode: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val source: String = "",
    val quality: String = "",
    val volume: Int = 0,
    val volumeMax: Int = 0,
    val interfaceRunning: Boolean = false,
    /** The TV's queue around its current track, present when the state was requested in full. */
    val queue: List<com.music.spotui.data.entity.SongsModel> = emptyList(),
    /** Index of the current track in [queue], or -1. */
    val queueIndex: Int = -1,
) {
    companion object {
        fun fromJson(o: JSONObject) = TvRemoteState(
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album"),
            coverUri = o.optString("coverUri"),
            spotifyTrackId = o.optString("spotifyTrackId"),
            playing = o.optBoolean("playing"),
            shuffle = o.optBoolean("shuffle"),
            repeat = o.optBoolean("repeat"),
            shuffleMode = o.optString("shuffleMode"),
            repeatMode = o.optString("repeatMode"),
            positionMs = o.optLong("positionMs"),
            durationMs = o.optLong("durationMs"),
            source = o.optString("source"),
            quality = o.optString("quality"),
            volume = o.optInt("volume"),
            volumeMax = o.optInt("volumeMax"),
            interfaceRunning = o.optBoolean("interfaceRunning"),
            queue = TvRemote.parseSongs(o.optJSONArray("queue")),
            queueIndex = o.optInt("queueIndex", -1),
        )
    }
}

/**
 * Phone-side client for controlling a paired TV over the local network.
 *
 * Requests are signed with the pairing key and the command body is AES-GCM encrypted with it.
 * The TV's clock offset is measured once per TV (`GET /v1/tv/time`) and every signature and
 * command stamp uses TV time, so a television whose clock is off still accepts the phone.
 */
object TvRemoteClient {

    private val clockOffsets = ConcurrentHashMap<String, Long>()

    /** Reads the TV's current playback state. */
    suspend fun state(tv: PairedTv, full: Boolean = false): Result<TvRemoteState> =
        send(tv, JSONObject().put("cmd", "state").put("full", full))

    /** Sends this phone's sound settings (equalizer, effects, speed) to [tv]. */
    suspend fun sound(tv: PairedTv, prefs: JSONObject): Result<TvRemoteState> =
        send(tv, JSONObject().put("cmd", "sound").put("prefs", prefs))

    /** Sends a simple command such as `toggle`, `next`, `previous` or `pause`. */
    suspend fun command(tv: PairedTv, cmd: String, extra: Map<String, Any> = emptyMap()): Result<TvRemoteState> {
        val body = JSONObject().put("cmd", cmd)
        for ((k, v) in extra) body.put(k, v)
        return send(tv, body)
    }

    /** Starts [songs] at [index] on the TV, from [positionMs], and opens its Now Playing screen. */
    suspend fun playQueue(
        tv: PairedTv,
        songs: List<SongsModel>,
        index: Int,
        positionMs: Long,
        contextName: String,
    ): Result<TvRemoteState> {
        // Long queues are trimmed around the current track to keep the request small.
        val start = (index - 50).coerceAtLeast(0)
        val window = songs.subList(start, (start + 300).coerceAtMost(songs.size))
        val body = JSONObject()
            .put("cmd", "playQueue")
            .put("songs", TvRemote.songsToJson(window))
            .put("index", index - start)
            .put("positionMs", positionMs)
            .put("context", contextName)
        return send(tv, body)
    }

    /** Headers for a signed request to [tv], with the timestamp in the TV's clock. */
    suspend fun signedHeaders(tv: PairedTv, method: String, path: String, extra: Map<String, String> = emptyMap()): Map<String, String> {
        val key = TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64)
        val ts = (System.currentTimeMillis() + clockOffset(tv)) / 1000L
        val sig = TvSyncCrypto.signRequest(key, method, path, ts)
        return buildMap {
            putAll(extra)
            put(TvLanHttp.HEADER_PAIR_ID, tv.pairId)
            put(TvLanHttp.HEADER_TIMESTAMP, ts.toString())
            put(TvLanHttp.HEADER_AUTH, sig)
        }
    }

    private suspend fun clockOffset(tv: PairedTv): Long {
        clockOffsets[tv.pairId]?.let { return it }
        val offset = withContext(Dispatchers.IO) {
            runCatching {
                val before = System.currentTimeMillis()
                val resp = TvLanHttp.execute(tv.tvHost, tv.tvPort, "GET", "/v1/tv/time", connectTimeoutMs = 1_500, readTimeoutMs = 2_500)
                val after = System.currentTimeMillis()
                if (!resp.isSuccessful) return@runCatching 0L
                val tvNow = JSONObject(String(resp.body, StandardCharsets.UTF_8)).optLong("now")
                if (tvNow <= 0L) 0L else tvNow - (before + after) / 2L
            }.getOrDefault(0L)
        }
        clockOffsets[tv.pairId] = offset
        return offset
    }

    private suspend fun send(tv: PairedTv, body: JSONObject): Result<TvRemoteState> = withContext(Dispatchers.IO) {
        runCatching {
            val key = TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64)
            body.put("sentAt", System.currentTimeMillis() + clockOffset(tv))
            body.put("nonce", UUID.randomUUID().toString())
            val path = "/v1/remote"
            val encrypted = TvSyncCrypto.encryptAesGcm(key, body.toString().toByteArray(StandardCharsets.UTF_8))
            val resp = TvLanHttp.execute(
                host = tv.tvHost,
                port = tv.tvPort,
                method = "POST",
                pathAndQuery = path,
                headers = signedHeaders(tv, "POST", path, mapOf("Content-Type" to "application/octet-stream")),
                body = encrypted,
                connectTimeoutMs = 2_000,
                readTimeoutMs = 6_000,
            )
            if (resp.statusCode == 401) {
                clockOffsets.remove(tv.pairId)
                throw IllegalStateException("${tv.tvName} did not accept this phone. Pair again from the TV.")
            }
            if (!resp.isSuccessful) throw IllegalStateException("${tv.tvName} answered HTTP ${resp.statusCode}.")
            val plain = TvSyncCrypto.decryptAesGcm(key, resp.body)
            TvRemoteState.fromJson(JSONObject(String(plain, StandardCharsets.UTF_8)))
        }
    }
}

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
import com.music.spotui.stream.Lang
import com.music.spotui.update.ShownError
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
    ): Result<TvRemoteState> {
        // Long queues are trimmed around the current track to keep the request small.
        val start = (index - 50).coerceAtLeast(0)
        val window = songs.subList(start, (start + 300).coerceAtMost(songs.size))
        val body = JSONObject()
            .put("cmd", "playQueue")
            .put("songs", TvRemote.songsToJson(window))
            .put("index", index - start)
            .put("positionMs", positionMs)
        return send(tv, body)
    }

    /**
     * Posts what [content] returns, encrypted, to [tv]. The request is signed with the time in the
     * TV's clock. A refusal can mean that this clock was put right since it was read, so it is read
     * again and the request sent once more.
     */
    internal suspend fun post(
        tv: PairedTv, path: String, connectTimeoutMs: Int, readTimeoutMs: Int, content: suspend () -> ByteArray,
    ): TvLanHttp.Response {
        val readBefore = clockOffsets.containsKey(tv.pairId)
        val answer = postOnce(tv, path, connectTimeoutMs, readTimeoutMs, content)
        if (answer.statusCode != 401 && answer.statusCode != 403) return answer
        clockOffsets.remove(tv.pairId)
        return if (readBefore) postOnce(tv, path, connectTimeoutMs, readTimeoutMs, content) else answer
    }

    private suspend fun postOnce(
        tv: PairedTv, path: String, connectTimeoutMs: Int, readTimeoutMs: Int, content: suspend () -> ByteArray,
    ): TvLanHttp.Response {
        val key = TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64)
        val body = TvSyncCrypto.encryptAesGcm(key, content())
        val ts = (System.currentTimeMillis() + clockOffset(tv)) / 1000L
        val headers = mapOf(
            "Content-Type" to "application/octet-stream",
            TvLanHttp.HEADER_PAIR_ID to tv.pairId,
            TvLanHttp.HEADER_TIMESTAMP to ts.toString(),
            TvLanHttp.HEADER_AUTH to TvSyncCrypto.signRequest(key, "POST", path, ts),
        )
        return TvLanHttp.execute(tv.tvHost, tv.tvPort, "POST", path, headers, body, connectTimeoutMs, readTimeoutMs)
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
            body.put("nonce", UUID.randomUUID().toString())
            val resp = post(tv, "/v1/remote", connectTimeoutMs = 2_000, readTimeoutMs = 6_000) {
                body.put("sentAt", System.currentTimeMillis() + clockOffset(tv)).toString().toByteArray(StandardCharsets.UTF_8)
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ShownError(Lang.format("Pair {} again", tv.label))
            }
            if (!resp.isSuccessful) throw IllegalStateException("${tv.tvName} answered HTTP ${resp.statusCode}.")
            val plain = TvSyncCrypto.decryptAesGcm(key, resp.body)
            TvRemoteState.fromJson(JSONObject(String(plain, StandardCharsets.UTF_8)))
        }
    }
}

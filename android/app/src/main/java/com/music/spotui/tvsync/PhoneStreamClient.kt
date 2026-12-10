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

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * TV side of [PhoneStreamRelay]: asks the paired phone to stream a track with the phone's own
 * sources, so the TV does not have to resolve it with its extensions.
 *
 * [open] confirms the stream (the phone resolves it while answering) and returns a descriptor for
 * [PhoneLanDataSource]. [prepareNext] does the same for the next track in the queue and keeps its
 * first bytes in the TV's playback cache, so that track starts at once. Answers are remembered for
 * a few minutes per track, so a prepared track needs no second request.
 */
@OptIn(UnstableApi::class)
object PhoneStreamClient {

    private const val TAG = "PhoneStreamClient"
    private const val CONFIRMED_TTL_MS = 6L * 60_000L
    private const val PREPARE_BYTES = 768L * 1024L
    // The phone asks its sources in order, which can take as long as a tap on the phone does
    // (a slow source times out after several seconds before the next is asked).
    private const val PROBE_READ_TIMEOUT_MS = 16_000

    /** What the phone answered when it had no stream: the sources it tried and the next one. */
    class Declined(val tried: Set<String>, val next: String)

    private val declined = ConcurrentHashMap<String, Declined>()

    private class Known(val stream: ConfirmedPhoneStream, val atMs: Long)

    private val confirmed = ConcurrentHashMap<String, Known>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "Spotishit-phone-prepare").apply { isDaemon = true } }

    @Volatile
    private var preparing: String? = null

    /** True when streams may be asked of the paired phone now. */
    fun available(context: Context): Boolean {
        if (!TvMode.isTv(context)) return false
        if (!TvSyncStore.isTvStreamFromPhoneEnabled(context)) return false
        val phone = TvSyncStore.pairedPhone(context) ?: return false
        return phone.streamDownloadsEnabled && !PhoneDownloadCatalog.isInUnreachableCooldown()
    }

    /**
     * The key under which the TV caches what the phone streams for [stream]. The phone can send
     * different files for one track over time (a lossless copy once, another source's file later),
     * so the key names the file by its length and type as well; bytes of two files never mix.
     */
    fun cacheKey(stream: ConfirmedPhoneStream, query: String): String =
        "phone-lan|${stream.pairId}|${stream.entry.spotifyTrackId.ifBlank { query }}|" +
            "${stream.contentLength}|${stream.mimeType}"

    /**
     * Confirms that the phone can stream [song] and returns the stream, or null. Blocking: the
     * phone resolves the track while answering, which can take a few seconds.
     */
    fun open(context: Context, song: SongsModel): ConfirmedPhoneStream? {
        val id = song.spotifyTrackId.trim()
        if (id.length != 22 || !available(context)) return null
        confirmed[id]?.let { known ->
            if (SystemClock.elapsedRealtime() - known.atMs < CONFIRMED_TTL_MS) return known.stream
            confirmed.remove(id, known)
        }
        val phone = TvSyncStore.pairedPhone(context) ?: return null
        val pairKey = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull() ?: return null
        val path = relayPath(song)
        declined.remove(id)
        val started = SystemClock.elapsedRealtime()
        var failure: Throwable? = null
        val response = runCatching {
            TvLanHttp.execute(
                host = phone.phoneHost,
                port = phone.phonePort,
                method = "HEAD",
                pathAndQuery = path,
                headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "HEAD", path),
                connectTimeoutMs = 900,
                readTimeoutMs = PROBE_READ_TIMEOUT_MS,
            )
        }.onFailure { failure = it }.getOrNull()
        val ms = SystemClock.elapsedRealtime() - started
        if (response == null) {
            // Only a failed connection means the phone is gone; a slow answer does not.
            val unreachable = failure is java.net.ConnectException || failure is java.net.NoRouteToHostException ||
                (failure is java.net.SocketTimeoutException && failure?.message.orEmpty().contains("connect", ignoreCase = true))
            Log.i(TAG, "phone did not answer for '${song.title}' in $ms ms (${failure?.javaClass?.simpleName})")
            if (unreachable) PhoneDownloadCatalog.markPhoneUnreachable()
            return null
        }
        PhoneDownloadCatalog.markPhoneReachable()
        if (!response.isSuccessful) {
            val tried = response.header(PhoneStreamRelay.HEADER_TRIED.lowercase(Locale.ROOT)).orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val next = response.header(PhoneStreamRelay.HEADER_NEXT.lowercase(Locale.ROOT)).orEmpty()
            declined[id] = Declined(tried, next)
            Log.i(TAG, "phone has no stream for '${song.title}' (HTTP ${response.statusCode}, $ms ms, tried $tried, next '$next')")
            return null
        }
        val mime = response.header(TvLanHttp.HEADER_MIME.lowercase(Locale.ROOT))?.takeIf { it.isNotBlank() }
            ?: response.header("content-type")?.takeIf { it.isNotBlank() }
            ?: "audio/mpeg"
        val quality = response.header(TvLanHttp.HEADER_QUALITY.lowercase(Locale.ROOT)).orEmpty()
        val length = response.header("content-length")?.toLongOrNull() ?: -1L
        val entry = RemoteDownloadEntry(
            songId = song.id,
            spotifyTrackId = id,
            url = song.url,
            title = song.title,
            singer = song.singer,
            album = song.album,
            coverUri = song.coverUri,
            durationMs = song.durationMs,
            bytes = length.coerceAtLeast(0L),
            ext = mime.substringAfter('/'),
            mimeType = mime,
            qualityLabel = quality,
        )
        val stream = ConfirmedPhoneStream(
            host = phone.phoneHost,
            port = phone.phonePort,
            pairId = phone.pairId,
            pairKey = pairKey,
            phoneName = phone.phoneName,
            pathAndQuery = path,
            contentLength = length,
            mimeType = mime,
            qualityLabel = quality,
            entry = entry,
        )
        confirmed[id] = Known(stream, SystemClock.elapsedRealtime())
        Log.i(TAG, "phone streams '${song.title}' ($quality, $length B) after $ms ms")
        return stream
    }

    /**
     * Has the phone prepare [song] (normally the next track) and keeps its first bytes in the TV's
     * playback cache. Runs in the background; a newer request replaces an older one.
     */
    fun prepareNext(context: Context, song: SongsModel?) {
        val app = context.applicationContext
        val id = song?.spotifyTrackId?.trim().orEmpty()
        if (song == null || id.length != 22 || preparing == id || !available(app)) return
        preparing = id
        worker.execute {
            try {
                if (preparing != id) return@execute
                val started = SystemClock.elapsedRealtime()
                val stream = open(app, song)
                if (stream != null) {
                    Log.i(TAG, "phone prepared '${song.title}' in ${SystemClock.elapsedRealtime() - started} ms")
                }
            } finally {
                if (preparing == id) preparing = null
            }
        }
    }

    /**
     * The phone's answer for [spotifyId] when it had no stream, or null. The TV skips the sources
     * the phone already tried and continues its own order from there (for example with Direct).
     */
    fun declinedFor(spotifyId: String): Declined? = declined[spotifyId.trim()]

    // Hints are sent one at a time; a newer hint of the same kind replaces one not yet sent.
    private val hintWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "Spotishit-phone-hints").apply { isDaemon = true } }
    private val pendingHints = ConcurrentHashMap<String, org.json.JSONObject>()

    /**
     * Tells the phone which songs this TV shows ([kind] "visible" or "context") or plays next
     * ("queue", the playing song first). The phone caches their starts, and the next songs whole,
     * so they start at once when played here.
     */
    fun hint(context: Context, kind: String, songs: List<SongsModel>, contextId: String = "") {
        val app = context.applicationContext
        if (songs.isEmpty() || !available(app)) return
        val body = org.json.JSONObject()
            .put("kind", kind)
            .put("contextId", contextId)
            .put("songs", TvRemote.songsToJson(songs))
        if (pendingHints.put(kind, body) != null) return
        hintWorker.execute {
            val next = pendingHints.remove(kind) ?: return@execute
            val phone = TvSyncStore.pairedPhone(app) ?: return@execute
            val pairKey = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull() ?: return@execute
            val path = "/v1/cache/hint"
            val payload = TvSyncCrypto.encryptAesGcm(pairKey, next.toString().toByteArray(Charsets.UTF_8))
            runCatching {
                TvLanHttp.execute(
                    host = phone.phoneHost,
                    port = phone.phonePort,
                    method = "POST",
                    pathAndQuery = path,
                    headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "POST", path, mapOf("Content-Type" to "application/octet-stream")),
                    body = payload,
                    connectTimeoutMs = 900,
                    readTimeoutMs = 3_000,
                )
            }.onFailure { Log.i(TAG, "cache hint not sent: ${it.message}") }
        }
    }

    /** Forgets confirmed streams, for example after the phone was unpaired. */
    fun clear() {
        confirmed.clear()
    }

    private fun relayPath(song: SongsModel): String {
        val params = buildList {
            add("spotifyId=${TvLanHttp.encodeUrlComponent(song.spotifyTrackId.trim())}")
            if (song.title.isNotBlank()) add("title=${TvLanHttp.encodeUrlComponent(song.title)}")
            if (song.singer.isNotBlank()) add("artist=${TvLanHttp.encodeUrlComponent(song.singer)}")
            if (song.album.isNotBlank()) add("album=${TvLanHttp.encodeUrlComponent(song.album)}")
            if (song.durationMs > 0) add("durationMs=${song.durationMs}")
        }.joinToString("&")
        return "/v1/stream/relay?$params"
    }
}

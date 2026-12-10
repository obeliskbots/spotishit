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
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * TV-side index of tracks downloaded on the paired Spotishit Mobile device.
 *
 * Seeded from the sync snapshot and refreshed from the phone's `/v1/downloads/index` endpoint on
 * demand so the TV UI can badge phone-hosted tracks and [com.music.spotui.di.SongPlayer] can
 * stream downloaded files straight from the phone over Wi-Fi before calling remote providers.
 */
object PhoneDownloadCatalog {

    private const val TAG = "PhoneDownloadCatalog"
    private const val UNREACHABLE_COOLDOWN_MS = 20_000L

    private val bySpotifyId = ConcurrentHashMap<String, RemoteDownloadEntry>()
    private val byUrl = ConcurrentHashMap<String, RemoteDownloadEntry>()
    private val byTitleArtist = ConcurrentHashMap<String, RemoteDownloadEntry>()

    private val _entries = MutableStateFlow<List<RemoteDownloadEntry>>(emptyList())

    /** Observable list of tracks currently available on the paired phone. */
    val entries: StateFlow<List<RemoteDownloadEntry>> = _entries.asStateFlow()

    @Volatile
    private var hydrated = false

    @Volatile
    private var phoneUnreachableUntilMs = 0L

    @Volatile
    private var lastRefreshMs = 0L

    /** Loads the persisted download manifest once per process. */
    fun hydrate(context: Context) {
        if (hydrated) return
        hydrated = true
        val cached = TvSyncStore.loadCachedPhoneDownloads(context)
        if (cached.isNotEmpty()) {
            replaceIndex(cached)
        }
    }

    /** Updates both the in-memory lookup maps and the persisted manifest. */
    fun update(context: Context, list: List<RemoteDownloadEntry>) {
        hydrated = true
        replaceIndex(list)
        TvSyncStore.saveCachedPhoneDownloads(context, list)
        lastRefreshMs = System.currentTimeMillis()
    }

    fun clear(context: Context) {
        bySpotifyId.clear()
        byUrl.clear()
        byTitleArtist.clear()
        _entries.value = emptyList()
        TvSyncStore.saveCachedPhoneDownloads(context, emptyList())
    }

    /** Records a transient LAN reachability failure so playback skips phone probing briefly. */
    fun markPhoneUnreachable() {
        phoneUnreachableUntilMs = System.currentTimeMillis() + UNREACHABLE_COOLDOWN_MS
        TvSyncStore.setPhoneOnline(false)
    }

    fun markPhoneReachable() {
        phoneUnreachableUntilMs = 0L
        TvSyncStore.setPhoneOnline(true)
    }

    fun isInUnreachableCooldown(): Boolean =
        System.currentTimeMillis() < phoneUnreachableUntilMs

    /** Fast in-memory check used by TV lists to show the "On Phone" indicator badge. */
    fun hasTrack(song: SongsModel?): Boolean = findInMemory(song, song?.url.orEmpty())?.cached == false

    /**
     * Resolves a phone-hosted download for [song] or [query] when TV streaming from phone is
     * enabled and a paired phone is configured. Returns null quickly when the phone is disabled,
     * unpaired, or in unreachable cooldown.
     */
    fun resolveForPlayback(context: Context, song: SongsModel?, query: String): Pair<PairedPhone, RemoteDownloadEntry>? {
        if (!TvMode.isTv(context)) return null
        if (!TvSyncStore.isTvStreamFromPhoneEnabled(context)) return null
        val phone = TvSyncStore.pairedPhone(context) ?: return null
        if (!phone.streamDownloadsEnabled) return null
        if (isInUnreachableCooldown()) return null
        hydrate(context)
        val entry = findInMemory(song, query) ?: return null
        return phone to entry
    }

    /** Refreshes the download manifest from the paired phone over LAN (blocking; call off UI thread). */
    fun refreshFromPhone(context: Context, force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshMs < 30_000L) return true
        val phone = TvSyncStore.pairedPhone(context) ?: return false
        if (!phone.streamDownloadsEnabled) return false
        val pairKey = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull() ?: return false
        val path = "/v1/downloads/index"
        var host = phone.phoneHost
        var port = phone.phonePort

        var resp = runCatching {
            TvLanHttp.execute(
                host = host,
                port = port,
                method = "GET",
                pathAndQuery = path,
                headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "GET", path),
                connectTimeoutMs = 1_500,
                readTimeoutMs = 5_000,
            )
        }.getOrNull()

        if (resp == null) {
            val relocated = TvLanDiscovery.locatePairedPhone(context, phone.pairId, pairKey)
            if (relocated != null) {
                host = relocated.first
                port = relocated.second
                TvSyncStore.updatePairedPhoneEndpoint(context, host, port)
                resp = runCatching {
                    TvLanHttp.execute(
                        host = host,
                        port = port,
                        method = "GET",
                        pathAndQuery = path,
                        headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "GET", path),
                        connectTimeoutMs = 1_500,
                        readTimeoutMs = 5_000,
                    )
                }.getOrNull()
            }
        }

        if (resp == null || !resp.isSuccessful) {
            markPhoneUnreachable()
            return false
        }

        return runCatching {
            val plaintext = TvSyncCrypto.decryptAesGcm(pairKey, resp.body)
            val list = TvSyncStore.json.decodeFromString<List<RemoteDownloadEntry>>(
                String(plaintext, StandardCharsets.UTF_8),
            )
            update(context, list)
            markPhoneReachable()
            Log.i(TAG, "Refreshed ${list.size} phone download(s) from ${phone.phoneName}")
            true
        }.getOrElse { err ->
            Log.w(TAG, "Failed parsing phone download index: ${err.message}")
            false
        }
    }

    /**
     * Checks that the paired phone still has [entry] ready to stream (fast HEAD probe, rediscovering
     * the phone's DHCP address if needed). Returns the confirmed `(host, port, contentLength, mime)`
     * or null when the phone is unreachable or no longer holds the file.
     */
    fun probeTrackAvailability(
        context: Context,
        phone: PairedPhone,
        entry: RemoteDownloadEntry,
    ): ConfirmedPhoneStream? {
        val pairKey = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull()
            ?: return null
        val pathAndQuery = buildDownloadPath(entry)

        fun tryHost(host: String, port: Int): ConfirmedPhoneStream? {
            val resp = runCatching {
                TvLanHttp.execute(
                    host = host,
                    port = port,
                    method = "HEAD",
                    pathAndQuery = pathAndQuery,
                    headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "HEAD", pathAndQuery),
                    connectTimeoutMs = 900,
                    readTimeoutMs = 1_500,
                )
            }.getOrNull() ?: return null
            if (!resp.isSuccessful) return null
            val len = resp.header("content-length")?.toLongOrNull() ?: entry.bytes
            val mime = resp.header("content-type")?.takeIf { it.isNotBlank() } ?: entry.mimeType
            val quality = resp.header(TvLanHttp.HEADER_QUALITY.lowercase(Locale.ROOT))
                ?.takeIf { it.isNotBlank() } ?: entry.qualityLabel
            return ConfirmedPhoneStream(
                host = host,
                port = port,
                pairId = phone.pairId,
                pairKey = pairKey,
                phoneName = phone.phoneName,
                pathAndQuery = pathAndQuery,
                contentLength = len,
                mimeType = mime,
                qualityLabel = quality,
                entry = entry,
            )
        }

        tryHost(phone.phoneHost, phone.phonePort)?.let {
            markPhoneReachable()
            return it
        }
        val relocated = TvLanDiscovery.locatePairedPhone(context, phone.pairId, pairKey, timeoutMs = 900L)
        if (relocated != null) {
            TvSyncStore.updatePairedPhoneEndpoint(context, relocated.first, relocated.second)
            tryHost(relocated.first, relocated.second)?.let {
                markPhoneReachable()
                return it
            }
        }
        markPhoneUnreachable()
        return null
    }

    fun buildDownloadPath(entry: RemoteDownloadEntry): String {
        val params = buildList {
            if (entry.spotifyTrackId.isNotBlank()) {
                add("spotifyId=${TvLanHttp.encodeUrlComponent(entry.spotifyTrackId)}")
            }
            if (entry.url.isNotBlank()) {
                add("url=${TvLanHttp.encodeUrlComponent(entry.url)}")
            }
            if (entry.title.isNotBlank()) {
                add("title=${TvLanHttp.encodeUrlComponent(entry.title)}")
            }
            if (entry.singer.isNotBlank()) {
                add("artist=${TvLanHttp.encodeUrlComponent(entry.singer)}")
            }
        }.joinToString("&")
        return "/v1/downloads/file?$params"
    }

    private fun findInMemory(song: SongsModel?, query: String): RemoteDownloadEntry? {
        val spotifyId = song?.spotifyTrackId?.trim().orEmpty()
            .ifEmpty { extractSpotifyTrackId(query) }
        if (spotifyId.isNotEmpty()) {
            bySpotifyId[spotifyId]?.let { return it }
        }
        if (query.isNotBlank()) {
            byUrl[query]?.let { return it }
        }
        if (song != null && song.url.isNotBlank()) {
            byUrl[song.url]?.let { return it }
        }
        if (song != null && song.title.isNotBlank()) {
            val key = titleArtistKey(song.title, song.singer)
            byTitleArtist[key]?.let { return it }
        }
        return null
    }

    private fun replaceIndex(list: List<RemoteDownloadEntry>) {
        bySpotifyId.clear()
        byUrl.clear()
        byTitleArtist.clear()
        for (entry in list) {
            if (entry.spotifyTrackId.isNotBlank()) {
                bySpotifyId[entry.spotifyTrackId.trim()] = entry
            }
            if (entry.url.isNotBlank()) {
                byUrl[entry.url] = entry
            }
            if (entry.title.isNotBlank()) {
                byTitleArtist[titleArtistKey(entry.title, entry.singer)] = entry
            }
        }
        // Cached copies are streamed like downloads but are not listed as the phone's downloads.
        _entries.value = list.filterNot { it.cached }
    }

    private fun extractSpotifyTrackId(query: String): String {
        if (query.startsWith("spotify:track:")) return query.removePrefix("spotify:track:").trim()
        val marker = "open.spotify.com/track/"
        val idx = query.indexOf(marker)
        if (idx >= 0) {
            return query.substring(idx + marker.length).substringBefore('?').substringBefore('/').trim()
        }
        return ""
    }

    internal fun titleArtistKey(title: String, artist: String): String {
        val t = normalizeMatch(title)
        val a = normalizeMatch(artist.substringBefore(','))
        return "$t|$a"
    }

    private fun normalizeMatch(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}

/** Verified LAN download stream descriptor ready for [PhoneLanDataSource]. */
data class ConfirmedPhoneStream(
    val host: String,
    val port: Int,
    val pairId: String,
    val pairKey: ByteArray,
    val phoneName: String,
    val pathAndQuery: String,
    val contentLength: Long,
    val mimeType: String,
    val qualityLabel: String,
    val entry: RemoteDownloadEntry,
)

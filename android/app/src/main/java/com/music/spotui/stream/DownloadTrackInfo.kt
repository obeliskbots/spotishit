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
package com.music.spotui.stream

import android.util.Log
import android.util.LruCache
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.music.spotui.threads.Workers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Release details of a downloaded track that the song list does not carry: its position on the
 * album, the disc, the album's artists and its release date. [DownloadMetadata] writes them into
 * the saved file's tags, so music players and file managers sort an album in its track order
 * (GitHub issue 6). The files the download sources deliver do not carry these tags themselves.
 *
 * The details come from the catalog's album page, found through the track. Albums are kept in
 * memory, so saving a whole album asks for it once.
 */
object DownloadTrackInfo {

    private const val TAG = "SpotishitTags"
    private const val TIMEOUT_MS = 8_000L
    private const val ASK_AGAIN_MS = 1_500L
    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    /** What the tags of one track receive. Any value may be missing. */
    class Info(
        @JvmField val trackNumber: Int?,
        @JvmField val trackTotal: Int?,
        @JvmField val discNumber: Int?,
        @JvmField val albumArtist: String?,
        @JvmField val releaseDate: String?,
        /** The first of the album's artists, for sorting its songs into folders. */
        val firstAlbumArtist: String? = null,
    )

    private val ahead = Workers.background("Spotishit-track-details")
    private val albums = LruCache<String, SpotifyAlbum>(16)
    private val albumOfTrack = LruCache<String, String>(256)

    /** True when [trackId] is a catalog id, whose release details can be looked up. */
    @JvmStatic
    fun isCatalogId(trackId: String): Boolean = CATALOG_ID.matches(trackId)

    /**
     * Looks up [trackId] (a 22-character catalog id) and asks once more when there was no answer.
     * Blocks for at most a few seconds and must not be called on the main thread. Returns null
     * when nothing could be found.
     */
    @JvmStatic
    fun lookup(trackId: String): Info? {
        if (!isCatalogId(trackId)) return null
        // A network lookup never holds up the interface; the file is then tagged without them.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return null
        return runCatching {
            runBlocking { withTimeoutOrNull(TIMEOUT_MS) { find(trackId) ?: run { delay(ASK_AGAIN_MS); find(trackId) } } }
        }.onFailure { Log.w(TAG, "track details unavailable: ${it.javaClass.simpleName}") }.getOrNull()
    }

    /** Looks up [trackId] while its file is still being downloaded, so the tags need not wait for it. */
    fun lookAhead(trackId: String) {
        if (isCatalogId(trackId)) ahead.execute { lookup(trackId) }
    }

    private suspend fun find(trackId: String): Info? {
        val albumId = albumOfTrack.get(trackId)
            ?: Spotify.tracksMetadata(listOf(trackId)).getOrNull()?.firstOrNull()?.album?.id
                ?.takeIf { it.isNotBlank() }
                ?.also { albumOfTrack.put(trackId, it) }
        val album = albumId?.let { id -> albums.get(id) ?: Spotify.album(id).getOrNull()?.also { albums.put(id, it) } }
        val listed = album?.tracks?.items?.firstOrNull { it.id == trackId }
        // The album page lists its first 50 tracks; a later track is asked for on its own.
        val single = if (listed?.trackNumber == null) Spotify.track(trackId).getOrNull() else null
        val trackNumber = listed?.trackNumber ?: single?.trackNumber
        val discNumber = listed?.discNumber ?: single?.discNumber
        val artists = (album?.artists?.takeIf { it.isNotEmpty() } ?: single?.album?.artists.orEmpty())
            .map { it.name }.filter { it.isNotBlank() }
        val date = album?.releaseDate ?: single?.album?.releaseDate
        if (trackNumber == null && artists.isEmpty() && date.isNullOrBlank()) return null
        return Info(
            trackNumber = trackNumber,
            // The album's count is a per-disc total only on a single-disc release.
            trackTotal = album?.totalTracks?.takeIf {
                it > 0 && trackNumber != null && it >= trackNumber &&
                    album.tracks?.items.orEmpty().all { item -> (item.discNumber ?: 1) == 1 }
            },
            discNumber = discNumber,
            albumArtist = artists.takeIf { it.isNotEmpty() }?.joinToString(", "),
            releaseDate = date?.takeIf { it.isNotBlank() }?.let(::shortDate),
            firstAlbumArtist = artists.firstOrNull(),
        )
    }

    /** `2021-03-05T00:00:00Z` becomes `2021-03-05`; a year or year and month is kept as it is. */
    internal fun shortDate(value: String): String = value.substringBefore('T').trim()
}

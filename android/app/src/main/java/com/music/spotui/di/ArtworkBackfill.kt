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

package com.music.spotui.di

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.metrolist.spotify.Spotify
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.dj.DjHook
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves missing cover artwork URLs for tracks that entered the queue without one (for example,
 * history-seeded DJ tracks or restored sessions) using local caches first and Spotify track
 * metadata when online.
 */
object ArtworkBackfill {
    private const val PREF_NAME = "artwork_backfill_v1"
    private const val MAX_PREF_ENTRIES = 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    // Covers looked up this run, by Spotify track id. Every cover is also saved in preferences, so
    // only the most recent are kept here; without a limit this gained one entry per song shown.
    private val memoryBySid: MutableMap<String, String> = com.music.spotui.cache.RecentMap.threadSafe(500)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Whether [text] has the form of a Spotify id: 22 letters and digits. Every song of a queue is
     * looked at when the queue is set, and a regular expression took over a second for 10,000 songs
     * on a slow phone.
     */
    internal fun isSpotifyId(text: String): Boolean =
        text.length == 22 && text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    /** Records a known non-blank cover URL for [spotifyTrackId] so later rows reuse it immediately. */
    fun remember(spotifyTrackId: String, coverUri: String) {
        val sid = spotifyTrackId.trim()
        val url = coverUri.trim()
        if (sid.isNotEmpty() && url.isNotEmpty() && isSpotifyId(sid)) {
            memoryBySid[sid] = url
        }
    }

    /** Fast non-blocking lookup from in-memory maps and the active DJ catalog. */
    fun peekMemory(spotifyTrackId: String): String {
        val sid = spotifyTrackId.trim()
        if (sid.isEmpty()) return ""
        memoryBySid[sid]?.takeIf { it.isNotBlank() }?.let { return it }
        DjHook.cachedCover(sid).takeIf { it.isNotBlank() }?.let {
            memoryBySid[sid] = it
            return it
        }
        return ""
    }

    /** Extracts a 22-character Spotify track ID from a [SongsModel], falling back to its play URL. */
    fun extractSpotifyTrackId(song: SongsModel?): String {
        if (song == null) return ""
        val direct = song.spotifyTrackId.trim()
        if (isSpotifyId(direct)) return direct
        val url = song.url.trim()
        if (url.startsWith("spotify:track:")) {
            val candidate = url.removePrefix("spotify:track:")
                .substringBefore('|')
                .substringBefore('?')
                .trim()
            if (isSpotifyId(candidate)) return candidate
        }
        return ""
    }

    /**
     * Resolves a missing cover URL for [songId] / [spotifyTrackId] in the background and patches
     * [state] when a cover URL is found. Safe to call repeatedly; concurrent lookups for the same
     * Spotify track ID are deduplicated.
     */
    fun resolveIfMissing(
        context: Context?,
        state: CurrentSongState,
        songId: Int,
        spotifyTrackId: String,
        title: String,
        singer: String,
    ) {
        val app = context?.applicationContext ?: return
        val sid = spotifyTrackId.trim()
        val dedupeKey = sid.ifEmpty { "id:$songId:${title.trim().lowercase()}" }
        if (!inFlight.add(dedupeKey)) return

        scope.launch {
            try {
                val resolved = findLocalCover(app, songId, sid, title, singer)
                    ?: fetchRemoteCover(app, sid)
                if (!resolved.isNullOrBlank()) {
                    if (isSpotifyId(sid)) {
                        memoryBySid[sid] = resolved
                        savePrefCover(app, sid, resolved)
                        DjHook.updateCover(sid, resolved)
                    }
                    mainHandler.post {
                        state.updateMissingCover(songId, sid, resolved)
                    }
                }
            } finally {
                inFlight.remove(dedupeKey)
            }
        }
    }

    private fun findLocalCover(
        context: Context,
        songId: Int,
        sid: String,
        title: String,
        singer: String,
    ): String? {
        knownCover(context, sid)?.let { return it }
        runCatching {
            for ((song, _) in getDownloadedEntries(context)) {
                val candidateCover = song.coverUri.trim()
                if (candidateCover.isEmpty()) continue
                if (sid.isNotEmpty() && song.spotifyTrackId == sid) return candidateCover
                if (songId != 0 && song.id == songId) return candidateCover
            }
        }
        return findHistoryCover(getListeningHistory(context), songId, title, singer)
    }

    /** Finds local artwork for a downloaded file whose index or tags have no cover URL. */
    internal fun localDownloadCover(
        context: Context,
        song: SongsModel,
        path: String,
        history: () -> List<HistoryEntry>,
    ): String? {
        val embedded = PlaybackArtwork.embeddedDownloadArtwork(path)
        if (embedded != null) return Uri.fromFile(embedded).toString()
        return knownCover(context, extractSpotifyTrackId(song))
            ?: findHistoryCover(history(), song.id, song.title, song.singer)
    }

    /**
     * A web cover address for a downloaded [song], for another device that cannot open this
     * phone's files: the song's own address when it is one, else a remembered address for its
     * Spotify track or one from the listening history. No network request is made.
     */
    fun webCoverForDownload(context: Context, song: SongsModel, history: () -> List<HistoryEntry>): String {
        song.coverUri.trim().takeIf(::isWebAddress)?.let { return it }
        knownCover(context, extractSpotifyTrackId(song))?.takeIf(::isWebAddress)?.let { return it }
        return findHistoryCover(history(), song.id, song.title, song.singer)?.takeIf(::isWebAddress).orEmpty()
    }

    /**
     * A web cover address for [spotifyTrackId]: a remembered one, or else the album image from the
     * track's Spotify metadata, which is then remembered. Returns null when none is found.
     */
    suspend fun webCover(context: Context, spotifyTrackId: String): String? {
        val sid = spotifyTrackId.trim()
        if (!isSpotifyId(sid)) return null
        knownCover(context, sid)?.takeIf(::isWebAddress)?.let { return it }
        val fetched = fetchRemoteCover(context, sid) ?: return null
        memoryBySid[sid] = fetched
        savePrefCover(context, sid, fetched)
        return fetched
    }

    private fun isWebAddress(value: String): Boolean =
        value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)

    private fun knownCover(context: Context, sid: String): String? =
        sid.takeIf { it.isNotEmpty() }?.let {
            peekMemory(it).takeIf(String::isNotBlank)
                ?: readPrefCover(context, it)?.takeIf(String::isNotBlank)
        }

    private suspend fun fetchRemoteCover(context: Context, sid: String): String? {
        if (!isSpotifyId(sid)) return null
        if (NetworkNotice.isOffline(context)) return null
        val track = Spotify.track(sid).getOrNull() ?: return null
        val images = track.album?.images.orEmpty()
        // Pick the highest-resolution available album image (typically 640 px) so both Now Playing
        // and compact thumbnails share the same high-quality cached artwork.
        val best = images.maxByOrNull { it.width ?: 0 } ?: images.firstOrNull()
        return best?.url?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun readPrefCover(context: Context, sid: String): String? = runCatching {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(sid, null)
    }.getOrNull()

    private fun savePrefCover(context: Context, sid: String, url: String) {
        runCatching {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            if (prefs.all.size >= MAX_PREF_ENTRIES) {
                editor.clear()
            }
            editor.putString(sid, url).apply()
        }
    }
}

internal fun findHistoryCover(history: List<HistoryEntry>, songId: Int, title: String, singer: String): String? {
    val cleanTitle = title.trim()
    val leadArtist = singer.substringBefore(',').trim()
    val exact = if (songId != 0 && songId != -1) {
        history.firstOrNull { it.songId == songId && it.image.isNotBlank() }
    } else {
        null
    }
    val matching = exact ?: history.firstOrNull {
        it.image.isNotBlank() && cleanTitle.isNotEmpty() && it.title.trim().equals(cleanTitle, ignoreCase = true) &&
            (leadArtist.isEmpty() || it.singer.substringBefore(',').trim().equals(leadArtist, ignoreCase = true))
    }
    return matching?.image?.trim()
}

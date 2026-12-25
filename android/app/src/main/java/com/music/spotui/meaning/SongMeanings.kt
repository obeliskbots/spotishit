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
package com.music.spotui.meaning

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalSong
import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.lyrics.SpicyData
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Song meanings from Genius: the request that the meaning sheet shows, and a small memory cache
 * of lookups so reopening the sheet for the same song is immediate.
 *
 * [open] can be called from anywhere in the app (Kotlin or Java); Now Playing shows the sheet
 * while a request is set. A request with a [Request.line] opens on the notes for that line.
 */
object SongMeanings {

    /** A song to explain, and optionally the lyric line the listener asked about. */
    data class Request(
        val title: String,
        val artist: String,
        val trackId: String,
        val album: String,
        val durationMs: Long,
        val line: String?,
    )

    /** The open request, or null when the sheet is closed. */
    var request by mutableStateOf<Request?>(null)
        private set

    private const val NOT_FOUND_MS = 30 * 60_000L
    private const val MAX_ENTRIES = 24

    private class Entry(val result: MeaningResult, val at: Long)

    private val cache = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > MAX_ENTRIES
    }

    /** Whether [song] can be found on Genius: a song, and not a file on the phone that names no artist. */
    fun canExplain(song: SongsModel): Boolean =
        !song.url.startsWith("episode:") && !FreeAudiobooks.isChapter(song.url) && song.singer != LocalSong.UNKNOWN_ARTIST

    /** Opens the meaning sheet for a song. [line] is a lyric line to explain, or null for the whole song. */
    @JvmStatic
    @JvmOverloads
    fun open(title: String, artist: String, trackId: String = "", album: String = "", durationMs: Long = 0L, line: String? = null) {
        if (title.isBlank()) return
        request = Request(title, artist, trackId, album, durationMs, line?.trim()?.takeIf { it.isNotEmpty() })
    }

    /** Closes the sheet. */
    @JvmStatic
    fun close() {
        request = null
    }

    private fun key(title: String, artist: String) =
        GeniusMatch.normalize(GeniusMatch.baseTitle(title)) + "|" + GeniusMatch.normalize(GeniusMatch.leadArtist(artist))

    /** The Genius lookup for a song, from memory when it was made recently. [refresh] asks again. */
    suspend fun load(title: String, artist: String, refresh: Boolean = false): MeaningResult {
        val key = key(title, artist)
        if (!refresh) {
            synchronized(cache) { cache[key] }?.let { entry ->
                val fresh = entry.result is MeaningResult.Found ||
                    SystemClock.elapsedRealtime() - entry.at < NOT_FOUND_MS
                if (fresh) return entry.result
            }
        }
        val result = withContext(Dispatchers.IO) {
            runCatching { Genius.lookup(title, artist) }.getOrElse { MeaningResult.Failed(it.message ?: "error") }
        }
        if (result !is MeaningResult.Failed) {
            synchronized(cache) { cache[key] = Entry(result, SystemClock.elapsedRealtime()) }
        }
        return result
    }

    /**
     * The song's lyric lines as the lyrics view has them, used to put the notes in song order.
     * Waits at most a few seconds and returns an empty list when no lyrics are available.
     */
    suspend fun lyricLines(context: Context, request: Request): List<String> {
        val app = context.applicationContext
        return withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { continuation ->
                runCatching {
                    SpicyData.request(app, request.trackId, request.title, request.artist, request.album, request.durationMs) { data, _, _ ->
                        if (continuation.isActive) continuation.resume(LyricsTranslator.leadTexts(data))
                    }
                }.onFailure { if (continuation.isActive) continuation.resume(emptyList()) }
            }
        } ?: emptyList()
    }
}

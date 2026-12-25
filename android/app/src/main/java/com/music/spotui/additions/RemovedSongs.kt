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

package com.music.spotui.additions

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.Spotify.SpotifyException
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.stream.CatalogReads
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The names of songs that Spotify lists in a playlist without a title. They are looked for on the
 * phone first (songs played, saved and listed before) and then in the catalog, which still
 * describes some of them. Every answer is kept in a small file: a name for good, and that nobody
 * knows a song for [ASK_AGAIN_MS].
 */
internal object RemovedSongs {
    private const val TAG = "SpotishitAdditions"
    private const val FILE = "removed-songs.json"
    private const val ASK_AGAIN_MS = 30L * 24 * 3600 * 1000

    /** The most songs asked for on one visit to a playlist, and the requests sent together. */
    private const val MOST_ASKED = 100
    private const val ASKED_AT_ONCE = 4

    private val lock = Mutex()
    private var known: MutableMap<String, SongsModel>? = null

    /** When the catalog last said that it does not know a song, by [additionKey]. */
    private val unknown = HashMap<String, Long>()

    /** [rows] with the [names] of songs that have none. Returns [rows] itself when nothing changes. */
    fun named(rows: List<SongsModel>, names: Map<String, SongsModel>): List<SongsModel> {
        if (names.isEmpty() || rows.none { it.additionKey in names && PlaybackTransitionGuard.blank(it) }) return rows
        return rows.map { row ->
            val name = names[row.additionKey]?.takeIf { PlaybackTransitionGuard.blank(row) } ?: return@map row
            name.copy(id = row.id, addedAt = row.addedAt, spotifyPlayable = false)
        }
    }

    /** The [additionKey] of each song or episode in [rows] that has an address and no name. */
    fun nameless(rows: List<SongsModel>): Set<String> =
        rows.filter { PlaybackTransitionGuard.blank(it) && (it.spotifyTrackId.isNotBlank() || EpisodeNow.episodeId(it.url) != null) }
            .mapTo(HashSet()) { it.additionKey }

    /** [rows] of a playlist that was read again: a song that lost its name keeps the one it has in the copy [before]. */
    fun carried(rows: List<SongsModel>, before: List<SongsModel>?): List<SongsModel> {
        if (before == null || rows.none(PlaybackTransitionGuard::blank)) return rows
        return named(rows, before.filterNot(PlaybackTransitionGuard::blank).associateBy { it.additionKey })
    }

    /** What is known about the songs [ids], by [additionKey]; those nobody knows are left out. */
    suspend fun names(context: Context, ids: Set<String>): Map<String, SongsModel> {
        if (ids.isEmpty()) return emptyMap()
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            lock.withLock {
                val names = known ?: read(app).also { known = it }
                val before = names.size to unknown.size
                val onPhone = onPhone(app, ids - names.keys)
                names += onPhone
                val now = System.currentTimeMillis()
                // The catalog has nothing left to say about an episode without a name.
                val open = ids.filter { it !in names && EpisodeNow.episodeId(it) == null && now - (unknown[it] ?: 0L) > ASK_AGAIN_MS }
                if (open.isNotEmpty() && !NetworkNotice.isOffline(app)) names += inCatalog(app, open.take(MOST_ASKED), now)
                if (before != names.size to unknown.size) store(app, names)
                names.filterKeys { it in ids }
            }
        }
    }

    private fun onPhone(context: Context, ids: Set<String>): Map<String, SongsModel> {
        if (ids.isEmpty()) return emptyMap()
        val found = HashMap<String, SongsModel>()
        fun look(songs: List<SongsModel>) {
            for (song in songs) if (song.additionKey in ids && song.title.isNotBlank()) found.putIfAbsent(song.additionKey, song)
        }
        look(CachedSongIndex.all(context))
        look(getDownloadedSongs(context))
        look(HomeCache.likedSongs.orEmpty())
        HomeCache.playlistSongs.values.forEach(::look)
        // The history names a song by the number that follows from its track id or address.
        val numbers = (ids - found.keys).associateBy { row(it).id }
        if (numbers.isNotEmpty()) {
            for (entry in getListeningHistory(context)) {
                val id = numbers[entry.songId] ?: continue
                if (entry.title.isBlank() || id in found) continue
                found[id] = row(id, entry.title, entry.singer, entry.album, entry.image)
            }
        }
        return found
    }

    private fun row(key: String, title: String = "", artist: String = "", album: String = "", cover: String = ""): SongsModel {
        val episode = EpisodeNow.episodeId(key) != null
        return songRow(
            track = if (episode) "" else key,
            address = if (episode) key else "",
            title, artist, album, cover, explicit = false, durationMs = 0, addedAt = null,
        )
    }

    /** Asks the catalog for each of [ids]. One it answers without a name counts as not known. */
    private suspend fun inCatalog(context: Context, ids: List<String>, now: Long): Map<String, SongsModel> {
        SpotifyTokenProvider.ensurePublicCatalogToken(context)
        val gate = Semaphore(ASKED_AT_ONCE)
        val answers = coroutineScope { ids.map { id -> async { id to gate.withPermit { Spotify.track(id) } } }.awaitAll() }
        val found = HashMap<String, SongsModel>()
        for ((id, answer) in answers) {
            val song = answer.getOrNull()?.let(CatalogReads::songOf)
            val refused = (answer.exceptionOrNull() as? SpotifyException)?.statusCode == 404
            if (song != null) found[id] = song else if (answer.isSuccess || refused) unknown[id] = now
        }
        Log.d(TAG, "names of removed songs: ${found.size} of ${ids.size} in the catalog")
        return found
    }

    private fun read(context: Context): MutableMap<String, SongsModel> {
        val names = HashMap<String, SongsModel>()
        val file = File(context.filesDir, FILE)
        if (file.isFile) runCatching {
            val root = JSONObject(file.readText())
            val songs = root.getJSONArray("songs")
            for (index in 0 until songs.length()) Addition.fromJson(songs.getJSONObject(index))?.let { names[it.key] = it.song }
            val asked = root.getJSONObject("unknown")
            for (id in asked.keys()) unknown[id] = asked.getLong(id)
        }.onFailure { Log.w(TAG, "reading the names of removed songs failed: ${it.message}") }
        return names
    }

    private fun store(context: Context, names: Map<String, SongsModel>) {
        val root = JSONObject()
            .put("songs", JSONArray(names.values.map { Addition(it).toJson() }))
            .put("unknown", JSONObject(unknown as Map<*, *>))
        val temp = File(context.filesDir, "$FILE.tmp")
        runCatching {
            temp.writeText(root.toString())
            check(temp.renameTo(File(context.filesDir, FILE)))
        }.onFailure { Log.w(TAG, "storing the names of removed songs failed: ${it.message}") }
    }
}

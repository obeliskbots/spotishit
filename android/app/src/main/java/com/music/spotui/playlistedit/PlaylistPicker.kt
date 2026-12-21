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

package com.music.spotui.playlistedit

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The playlists offered by the Add to playlist sheet and the changes the sheet makes. The list
 * holds every playlist of the listener's library that the listener can add songs to (their own
 * and collaborative ones), read in full and kept for the session so the sheet opens with it.
 */
internal object PlaylistPicker {
    private const val TAG = "SpotishitPicker"

    /** Playlists read per request. */
    private const val PAGE = 50

    /** The most library entries read for the sheet. */
    private const val MAX_ENTRIES = 2_000

    /** Song count requests sent together. */
    private const val COUNTS_AT_ONCE = 4

    /** An order of the sheet's list, offered by its Sort control. */
    enum class Order(val label: String, val service: String?) {
        /** The library's own order: the playlists played or changed most recently first. */
        RECENTS("Recents", null),

        /** The playlists added to the library most recently first. */
        RECENTLY_ADDED("Recently added", "Recently Added"),

        /** By name, sorted on the device. */
        ALPHABETICAL("Alphabetical", null),
    }

    /** One playlist the listener can add songs to. [songs] is 0 when the library gave no count. */
    data class Choice(val id: String, val name: String, val cover: String, val songs: Int)

    private class Held(val generation: Long, val choices: List<Choice>)

    private val held = ConcurrentHashMap<Order, Held>()

    @Volatile
    private var owner: Pair<Long, String>? = null

    // Song counts read for the sheet this session, by playlist id, for the account generation
    // [countsGeneration]. The library list carries no counts, so each is read once.
    private val counts = ConcurrentHashMap<String, Int>()

    @Volatile
    private var countsGeneration = -1L

    /**
     * The number of songs known now for [choice]: from the library list, from a count read
     * earlier this session, or from its complete list in memory. Null when none is known.
     */
    fun knownSongs(choice: Choice): Int? {
        if (choice.songs > 0) return choice.songs
        if (countsGeneration == Api.HomeCache.generation()) counts[choice.id]?.let { return it }
        val rows = Api.HomeCache.playlistSongs[choice.id]
        return rows?.takeIf { Api.HomeCache.isComplete("playlist:${choice.id}", it) }?.size
    }

    /**
     * Reads the song count of each of [choices] not known yet, with one single-row request per
     * playlist, a few at a time, and returns every count known afterwards by playlist id. A count
     * that cannot be read is left out.
     */
    suspend fun readCounts(choices: List<Choice>): Map<String, Int> = withContext(Dispatchers.IO) {
        val generation = Api.HomeCache.generation()
        if (countsGeneration != generation) {
            counts.clear()
            countsGeneration = generation
        }
        val gate = Semaphore(COUNTS_AT_ONCE)
        coroutineScope {
            choices.filter { knownSongs(it) == null }.map { choice ->
                async {
                    val total = gate.withPermit { Spotify.playlistTracks(choice.id, limit = 1, offset = 0).getOrNull()?.total }
                    if (total != null && Api.HomeCache.generation() == generation) counts[choice.id] = total
                }
            }.awaitAll()
        }
        buildMap { for (choice in choices) knownSongs(choice)?.let { put(choice.id, it) } }
    }

    /** The list last read in [order] for the signed-in account, or null. */
    fun held(order: Order): List<Choice>? {
        if (order == Order.ALPHABETICAL) return held(Order.RECENTS)?.let(::alphabetical)
        return held[order]?.takeIf { it.generation == Api.HomeCache.generation() }?.choices
    }

    private fun alphabetical(list: List<Choice>): List<Choice> = list.sortedBy { it.name.lowercase() }

    /**
     * Reads the playlists the listener can add songs to, in [order], page by page. The list is
     * kept for the session; a list read for an account that was replaced meanwhile is not kept.
     */
    suspend fun read(context: Context, order: Order): Result<List<Choice>> = withContext(Dispatchers.IO) {
        if (order == Order.ALPHABETICAL) return@withContext read(context, Order.RECENTS).map(::alphabetical)
        val generation = Api.HomeCache.generation()
        runCatching {
            check(SpotifyTokenProvider.ensureToken(context.applicationContext)) { "not signed in" }
            val me = owner?.takeIf { it.first == generation }?.second
                ?: Spotify.userId().getOrNull()?.also { owner = generation to it }
            val all = ArrayList<com.metrolist.spotify.models.SpotifyPlaylist>()
            var offset = 0
            while (offset < MAX_ENTRIES) {
                val page = Spotify.myPlaylists(limit = PAGE, offset = offset, order = order.service).getOrThrow()
                all += page.items
                val step = page.consumedCount.takeIf { it > 0 } ?: page.items.size
                if (step <= 0) break
                offset += step
                if (offset >= page.total) break
            }
            all.asSequence()
                .filter { it.id.isNotBlank() }
                .filter { it.collaborative || me == null || it.owner?.id == me }
                .distinctBy { it.id }
                .map { playlist ->
                    Choice(
                        id = playlist.id,
                        name = playlist.name,
                        cover = playlist.images.firstOrNull { it.url.isNotBlank() }?.url.orEmpty(),
                        songs = playlist.tracks?.total ?: 0,
                    )
                }
                .toList()
                .also { if (Api.HomeCache.generation() == generation) held[order] = Held(generation, it) }
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "reading the playlists in order $order failed: ${it.message}")
        }
    }

    /**
     * The ids among [choices] of the playlists known to hold every song of [trackIds]: those whose
     * songs are held in memory and include them all.
     */
    fun holding(trackIds: Set<String>, choices: List<Choice>): Set<String> {
        if (trackIds.isEmpty()) return emptySet()
        return choices.mapNotNullTo(HashSet()) { choice ->
            val rows = Api.HomeCache.playlistSongs[choice.id] ?: return@mapNotNullTo null
            val ids = rows.mapTo(HashSet()) { it.spotifyTrackId }
            choice.id.takeIf { ids.containsAll(trackIds) }
        }
    }

    /** True when every song of [songs] with a catalog id is liked. */
    fun allLiked(context: Context, songs: List<SongsModel>): Boolean {
        val withIds = songs.filter { it.spotifyTrackId.isNotBlank() }
        return withIds.isNotEmpty() && withIds.all { isSongLiked(context, it.id.toString()) }
    }

    /**
     * Applies the sheet's changes once it has closed: [songs] are added to the playlists in
     * [addTo] (leaving out songs a playlist is known to hold already), removed from those in
     * [removeFrom] ([shown] gives the rows an open page of each showed, for taking a failed
     * removal back), and liked or unliked when [like] is not null. Runs on the main thread; the
     * notice pill reports the result.
     */
    fun apply(
        context: Context,
        songs: List<SongsModel>,
        addTo: List<Choice>,
        removeFrom: List<Choice>,
        like: Boolean?,
        shown: Map<String, List<SongsModel>>,
    ) {
        val app = context.applicationContext
        val usable = songs.filter { it.spotifyTrackId.isNotBlank() }.distinctBy { it.spotifyTrackId }
        val ids = usable.map { it.spotifyTrackId }
        if (ids.isEmpty()) return
        if (like != null) {
            usable.filter { isSongLiked(app, it.id.toString()) != like }
                .forEach { SpotifySync.setLiked(app, it.id, it.spotifyTrackId, like) }
            if (addTo.isEmpty() && removeFrom.isEmpty()) {
                AppNotice.success(Lang.t(if (like) "Added to Liked Songs" else "Removed from Liked Songs"))
            }
        }
        // Counts of the playlists changed here are read again the next time the sheet opens.
        (addTo + removeFrom).forEach { counts.remove(it.id) }
        removeFrom.forEach { choice ->
            PlaylistEdit.removeSongs(app, choice.id, ids.toSet(), shown[choice.id] ?: Api.HomeCache.playlistSongs[choice.id].orEmpty())
        }
        if (addTo.isEmpty()) return
        PlaylistEdit.inBackground {
            val failed = ArrayList<String>()
            for (choice in addTo) {
                val present = Api.HomeCache.playlistSongs[choice.id]?.mapTo(HashSet()) { it.spotifyTrackId }.orEmpty()
                val missing = ids.filter { it !in present }
                if (missing.isEmpty()) continue
                val added = PlaylistEdit.addSongs(app, choice.id, missing, usable)
                if (added == 0) failed += choice.name
            }
            when {
                failed.isNotEmpty() -> AppNotice.error(Lang.t("Couldn't add the songs to {}").replace("{}", failed.first()))
                addTo.size == 1 -> AppNotice.success(Lang.t("Added to {}").replace("{}", addTo.first().name))
                else -> AppNotice.success(Lang.t("Added to {} playlists").replace("{}", addTo.size.toString()))
            }
        }
    }
}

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
import com.music.spotui.additions.Addition
import com.music.spotui.additions.Additions
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.cache.AccountLists
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.stream.Lang
import com.music.spotui.ui.create.CreateFlow
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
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
import org.json.JSONArray
import org.json.JSONObject

/**
 * The playlists offered by the Add to playlist sheet and the changes the sheet makes. The list
 * holds every playlist of the listener's library that the listener can add songs to (their own
 * and collaborative ones), read in full and kept for the session so the sheet opens with it.
 * After them it holds the playlists of others in the library, to which songs are added on this
 * phone only ([Additions]).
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

    /**
     * One playlist the listener can add songs to. [songs] is 0 when the library gave no count.
     * [kept] marks a playlist of somebody else.
     */
    data class Choice(val id: String, val name: String, val cover: String, val songs: Int, val kept: Boolean = false)

    private class Held(val generation: Long, val choices: List<Choice>, val at: Long)

    /** How long a list read this session is used without reading it again. */
    private const val FRESH_MS = 90_000L
    private const val STORE = "save-choices"

    private val held = ConcurrentHashMap<Order, Held>()

    @Volatile
    private var owner: Pair<Long, String>? = null

    // Song counts read for the sheet this session, by playlist id, for the account generation
    // [countsGeneration]. The library list carries no counts, so each is read once.
    private val counts = ConcurrentHashMap<String, Int>()

    @Volatile
    private var countsGeneration = -1L

    // Playlists whose count is from an earlier read and is shown until it has been read again: it
    // may have changed in another app since.
    private val aged = ConcurrentHashMap.newKeySet<String>()

    /**
     * The number of songs known now for [choice]: from the library list, from a count read
     * earlier this session, or from its complete list in memory. Null when none is known.
     */
    fun knownSongs(choice: Choice): Int? {
        if (choice.songs > 0) return choice.songs
        if (countsGeneration == HomeCache.generation()) counts[choice.id]?.let { return it }
        val rows = HomeCache.playlistSongs[choice.id]
        return rows?.takeIf { HomeCache.isComplete("playlist:${choice.id}", it) }?.size
    }

    private val countGate = Semaphore(COUNTS_AT_ONCE)

    /**
     * The song count of [choice]: the one read lately, or else read with a single-row request.
     * The sheet asks for each row as it comes on screen, a few at a time, so a long list of
     * playlists is not read as a whole. Null when the count cannot be read.
     */
    suspend fun count(choice: Choice): Int? {
        knownSongs(choice)?.takeIf { choice.id !in aged }?.let { return it }
        val generation = HomeCache.generation()
        return withContext(Dispatchers.IO) {
            countGate.withPermit {
                knownSongs(choice)?.takeIf { choice.id !in aged }?.let { return@withPermit it }
                val total = Spotify.playlistTracks(choice.id, limit = 1, offset = 0).getOrNull()?.total ?: return@withPermit knownSongs(choice)
                keepCount(choice.id, total, generation)
                aged.remove(choice.id)
                total
            }
        }
    }

    private fun keepCount(id: String, total: Int, generation: Long) {
        if (HomeCache.generation() != generation) return
        if (countsGeneration != generation) {
            counts.clear()
            countsGeneration = generation
        }
        counts[id] = total
    }

    /** Moves the known count of [choice] by [change] songs, so the row is right the next time. */
    private fun shiftCount(choice: Choice, change: Int) {
        val known = knownSongs(choice) ?: return
        keepCount(choice.id, (known + change).coerceAtLeast(0), HomeCache.generation())
    }

    /**
     * The list last read in [order] for the signed-in account: from this session, or in Recents
     * order from the copy kept on the phone, so the first sheet of a session opens with it too.
     */
    fun held(context: Context, order: Order): List<Choice>? {
        held(order)?.let { return it }
        if (order != Order.RECENTS) return null
        val generation = HomeCache.generation()
        val stored = AccountLists.read(context, STORE)?.optJSONArray("choices") ?: return null
        val choices = List(stored.length()) { index ->
            val row = stored.getJSONObject(index)
            Choice(row.getString("id"), row.optString("name"), row.optString("cover"), 0, row.optBoolean("kept"))
                .also { if (row.has("songs")) keepCount(it.id, row.getInt("songs"), generation); aged.add(it.id) }
        }
        if (HomeCache.generation() == generation) held.putIfAbsent(Order.RECENTS, Held(generation, choices, at = 0L))
        return choices
    }

    private fun store(context: Context, scope: HomeCache.Scope, choices: List<Choice>) {
        val rows = JSONArray()
        for (choice in choices) {
            val row = JSONObject().put("id", choice.id).put("name", choice.name).put("cover", choice.cover)
            if (choice.kept) row.put("kept", true)
            knownSongs(choice)?.let { row.put("songs", it) }
            rows.put(row)
        }
        AccountLists.write(context, scope, STORE, JSONObject().put("choices", rows))
    }

    /** Marks the lists as old, so the next sheet reads them again; used when a playlist was created. */
    fun outdated() {
        held.replaceAll { _, value -> Held(value.generation, value.choices, at = 0L) }
    }

    /** The list last read in [order] for the signed-in account, or null. */
    fun held(order: Order): List<Choice>? {
        if (order == Order.ALPHABETICAL) return held(Order.RECENTS)?.let(::alphabetical)
        return held[order]?.takeIf { it.generation == HomeCache.generation() }?.choices
    }

    private fun now(): Long = System.nanoTime() / 1_000_000L

    private fun alphabetical(list: List<Choice>): List<Choice> = list.sortedBy { it.name.lowercase() }

    /**
     * Reads the playlists the listener can add songs to, in [order], page by page. The list is
     * kept for the session; a list read for an account that was replaced meanwhile is not kept.
     */
    suspend fun read(context: Context, order: Order): Result<List<Choice>> = withContext(Dispatchers.IO) {
        if (order == Order.ALPHABETICAL) return@withContext read(context, Order.RECENTS).map(::alphabetical)
        val generation = HomeCache.generation()
        val recent = held[order]
        if (recent != null && recent.generation == generation && recent.at != 0L && now() - recent.at < FRESH_MS) {
            return@withContext Result.success(recent.choices)
        }
        val scope = HomeCache.scope(context.applicationContext)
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
                .distinctBy { it.id }
                .map { playlist ->
                    Choice(
                        id = playlist.id,
                        name = playlist.name,
                        cover = playlist.images.firstOrNull { it.url.isNotBlank() }?.url.orEmpty(),
                        songs = playlist.tracks?.total ?: 0,
                        // Without the account id, treat a playlist that is not collaborative as someone else's.
                        kept = !playlist.collaborative && (me == null || playlist.owner?.id != me),
                    )
                }
                // Discover Weekly holds other songs every week.
                .filterNot { it.kept && it.name.contains("discover weekly", ignoreCase = true) }
                .toList()
                .also {
                    if (HomeCache.generation() == generation) {
                        held[order] = Held(generation, it, now())
                        it.forEach { choice -> aged.add(choice.id) }
                        if (order == Order.RECENTS) store(context.applicationContext, scope, it)
                    }
                }
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "reading the playlists in order $order failed: ${it.message}")
        }
    }

    /**
     * The ids among [choices] of the playlists known now to hold every song of [trackIds]: for one
     * song, what the playlist service answered earlier ([SongPlaylists]); otherwise the playlists
     * whose songs are held in memory and include them all.
     */
    fun holding(trackIds: Set<String>, choices: List<Choice>): Set<String> {
        if (trackIds.isEmpty()) return emptySet()
        val (ofOthers, own) = choices.partition { it.kept }
        val single = trackIds.singleOrNull()
        val held = if (single == null) heldIn(trackIds, own) else SongPlaylists.known(single) ?: SongPlaylists.withChanges(single, heldIn(trackIds, own))
        // A playlist of somebody else counts only for songs the listener added there, which are
        // the ones that can be taken out again.
        return held - ofOthers.mapTo(HashSet()) { it.id } + keptIn(trackIds, ofOthers)
    }

    /** The playlists of others among [choices] to which the listener added every song of [trackIds]. */
    fun keptIn(trackIds: Set<String>, choices: List<Choice>): Set<String> =
        choices.filter { choice -> choice.kept && Additions.of(choice.id).mapTo(HashSet()) { it.key }.containsAll(trackIds) }
            .mapTo(HashSet()) { it.id }

    private fun heldIn(trackIds: Set<String>, choices: List<Choice>): Set<String> {
        return choices.mapNotNullTo(HashSet()) { choice ->
            val rows = HomeCache.playlistSongs[choice.id] ?: return@mapNotNullTo null
            val ids = rows.mapTo(HashSet()) { it.spotifyTrackId }
            choice.id.takeIf { ids.containsAll(trackIds) }
        }
    }

    /** True when every song of [songs] with a catalog id is liked. */
    fun allLiked(context: Context, songs: List<SongsModel>): Boolean {
        val withIds = songs.filter { it.spotifyTrackId.isNotBlank() }
        return withIds.isNotEmpty() && withIds.all { isSongLiked(context, it.id.toString()) }
    }

    /** Adds [songs] to the playlist [id], just created as [name], and lists it in the Library. */
    fun fillNew(context: Context, songs: List<SongsModel>, id: String, name: String) {
        outdated()
        apply(context, songs, listOf(Choice(id, name, "", 0)), emptyList(), null, emptyMap())
        CreateFlow.revision++
    }

    /**
     * Applies the sheet's changes once it has closed: [songs] are added to the playlists in
     * [addTo] (leaving out songs a playlist is known to hold already), removed from those in
     * [removeFrom] ([shown] gives the rows an open page of each showed, for taking a failed
     * removal back), and liked or unliked when [like] is not null. Runs on the main thread. A
     * notice names what failed and, unless [quiet], the playlist that several songs were added to.
     */
    fun apply(
        context: Context,
        songs: List<SongsModel>,
        addTo: List<Choice>,
        removeFrom: List<Choice>,
        like: Boolean?,
        shown: Map<String, List<SongsModel>>,
        quiet: Boolean = false,
    ) {
        val app = context.applicationContext
        val usable = songs.filter { it.spotifyTrackId.isNotBlank() }.distinctBy { it.spotifyTrackId }
        val ids = usable.map { it.spotifyTrackId }
        if (ids.isEmpty()) {
            if (addTo.isNotEmpty()) AppNotice.error(Lang.t("Couldn't add to playlist"))
            return
        }
        if (like != null) {
            usable.filter { isSongLiked(app, it.id.toString()) != like }
                .forEach { song ->
                    SpotifySync.setLiked(app, song.id, song.spotifyTrackId, like, song) { ok ->
                        if (ok) LikedSongsViewModel.notifySavedState(song, like)
                    }
                }
        }
        val (keptRemovals, removals) = removeFrom.partition { it.kept }
        val (keptAdds, adds) = addTo.partition { it.kept }
        adds.forEach { shiftCount(it, ids.size) }
        removals.forEach { shiftCount(it, -ids.size) }
        removals.forEach { choice ->
            PlaylistEdit.removeSongs(app, choice.id, ids.toSet(), shown[choice.id] ?: HomeCache.playlistSongs[choice.id].orEmpty())
        }
        PlaylistEdit.inBackground {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                keptRemovals.forEach { Additions.remove(app, it.id, ids.toSet()) }
                keptAdds.forEach { choice -> Additions.add(app, choice.id, usable.map { Addition(it.copy(addedAt = now)) }) }
            }
            if (addTo.isEmpty()) return@inBackground
            val missingSongs = SongPlaylists.missing(app, adds.map { it.id }, ids)
            val refusals = coroutineScope {
                adds.map { choice ->
                    async {
                        val missing = missingSongs[choice.id].orEmpty()
                        val refused = missing.isNotEmpty() && PlaylistEdit.addSongs(app, choice.id, missing, usable) == 0
                        if (refused) shiftCount(choice, -ids.size)
                        refused
                    }
                }.awaitAll()
            }
            when {
                refusals.any { it } -> AppNotice.error(Lang.t("Couldn't add to playlist"))
                quiet -> Unit
                addTo.size == 1 -> AppNotice.successNamed(Lang.format("Added to {}", addTo.first().name), Lang.t("Added to playlist"))
                else -> AppNotice.success(Lang.format("Added to {} playlists", addTo.size))
            }
        }
    }
}

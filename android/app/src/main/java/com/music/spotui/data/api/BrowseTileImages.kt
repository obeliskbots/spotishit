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

package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import com.bumptech.glide.Glide
import com.metrolist.spotify.Spotify
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.data.entity.LibraryEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Search "Browse all" categories: each tile's cover and the playlists its category page lists.
 *
 * One playlist search per category answers both: the page shows the results, and the tile shows the
 * cover of the first one, tilted in the corner like the Spotify web player. Results are kept in
 * memory and in `files/search-browse.json`, so tiles and category pages show at once after a restart.
 *
 * [warm] runs when the app opens. On an unmetered network it looks up categories that were never
 * fetched or were fetched more than a day ago, and stores each tile cover in the image disk cache.
 * On a metered network it only reads what was saved before; a category that is still missing is
 * looked up when Search shows its tile.
 */
object BrowseTileImages {

    private const val TAG = "SpotishitBrowse"

    /** File holding the saved categories, in the app's files directory. */
    private const val FILE = "search-browse.json"

    /** Preferences of the earlier cover store, read once and then removed. */
    private const val OLD_PREFS = "nbplay_covers"

    /** Playlists listed on a category page. */
    private const val PAGE_SIZE = 24

    /** Categories looked up together by [warm]. */
    private const val CHUNK = 3

    /** Saved categories older than this are looked up again by [warm] on an unmetered network. */
    private const val FRESH_MS = 24L * 60 * 60 * 1000

    /** The search query of every Browse all tile, in the order the tiles are shown. */
    val queries = listOf(
        "Top hits",
        "Podcast",
        "Discover weekly",
        "New releases",
        "Pop",
        "Hip hop",
        "Rock",
        "Latin",
        "Country",
        "R&B",
        "K-pop",
        "Indie",
        "Electronic dance",
        "Metal",
        "Chill",
        "Top charts",
        "Workout",
        "Jazz",
    )

    /** One category's saved search: when it was made, and the playlists found. */
    private class Saved(val at: Long, val items: List<LibraryEntry>) {
        val cover: String get() = items.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty()
    }

    private val saved = ConcurrentHashMap<String, Saved>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Saved?>>()
    private val restored = AtomicBoolean(false)
    private val warmed = AtomicBoolean(false)
    private val networkWarmed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The saved cover of [genre], or an empty string; never makes a request. */
    fun cachedCover(genre: String): String = saved[genre]?.cover.orEmpty()

    /** The saved playlists of [genre], or null when it was never looked up; never makes a request. */
    fun cachedPage(genre: String): List<LibraryEntry>? = saved[genre]?.items

    /** Whether the saved playlists of [genre] are less than a day old. */
    fun isFresh(genre: String): Boolean = saved[genre]?.let { System.currentTimeMillis() - it.at in 0 until FRESH_MS } == true

    /**
     * Returns the cover URL for a browse category, or an empty string when no cover is available
     * (no catalog token, no matching playlist, or no image). A saved cover is returned without a
     * request; callers asking for the same category at once share one lookup.
     */
    suspend fun coverFor(context: Context, genre: String): String {
        restoreOffMain(context)
        saved[genre]?.let { return it.cover }
        return fetch(context, genre)?.cover.orEmpty()
    }

    /**
     * The playlists of a category page: the saved list when it is less than a day old, else a new
     * lookup (which also updates the tile cover). Returns null when the lookup fails and nothing
     * was saved before.
     */
    suspend fun pageFor(context: Context, genre: String): List<LibraryEntry>? {
        restoreOffMain(context)
        if (isFresh(genre)) return saved[genre]?.items
        return fetch(context, genre)?.items ?: saved[genre]?.items
    }

    /**
     * Restores the saved Browse all categories from disk off the main thread when the app opens.
     * Network refreshes are deferred until Search opens ([warmNetworkIfNeeded]) so idling on Home
     * issues no catalog or image requests for the Search tab.
     */
    @JvmStatic
    fun warm(context: Context) {
        if (!warmed.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            restore(app)
        }
    }

    /**
     * On an unmetered network, refreshes missing or day-old Browse all categories and stores their
     * tile covers in the image disk cache. Called once per process when Search is opened.
     */
    fun warmNetworkIfNeeded(context: Context) {
        if (!networkWarmed.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            restore(app)
            if (!BackgroundBudget.unmetered(app)) {
                Log.d(TAG, "Browse tiles: ${saved.size} saved, metered network, no lookups")
                return@launch
            }
            runCatching { prefetchSearchSection(app) }.onFailure { Log.d(TAG, "Browse warm stopped: ${it.message}") }
        }
    }

    /**
     * Looks up every category that is missing or older than a day, three at a time, and stores
     * each tile cover in the image disk cache. Returns once every category has finished.
     */
    suspend fun prefetchSearchSection(context: Context) {
        restore(context)
        val manager = runCatching { Glide.with(context.applicationContext) }.getOrNull()
        val looked = java.util.concurrent.atomic.AtomicInteger()
        queries.chunked(CHUNK).forEach { chunk ->
            kotlinx.coroutines.coroutineScope {
                chunk.map { genre ->
                    async {
                        if (!isFresh(genre)) { fetch(context, genre); looked.incrementAndGet() }
                        val cover = cachedCover(genre)
                        // Stores the encoded image only; the tile decodes it at its own size when shown.
                        if (cover.isNotBlank()) runCatching { manager?.downloadOnly()?.load(cover)?.preload() }
                    }
                }.awaitAll()
            }
        }
        Log.d(TAG, "Browse tiles ready: ${saved.size} of ${queries.size}, ${looked.get()} looked up")
    }

    /** Searches playlists for [genre] and saves the result; callers asking at once share one search. */
    private suspend fun fetch(context: Context, genre: String): Saved? {
        val request = CompletableDeferred<Saved?>()
        val active = inFlight.putIfAbsent(genre, request)
        if (active != null) return active.await()
        try {
            val app = context.applicationContext
            val result = if (SpotifyTokenProvider.ensurePublicCatalogToken(app)) {
                Spotify.search(genre, types = listOf("playlist"), limit = PAGE_SIZE).getOrNull()?.let { found ->
                    found.playlists?.items.orEmpty().map { p ->
                        LibraryEntry(
                            spotifyId = p.id,
                            name = p.name,
                            subtitle = "Playlist" + (p.owner?.displayName?.let { " • $it" } ?: ""),
                            coverUri = p.images.firstOrNull()?.url ?: "",
                            isPlaylist = true,
                        )
                    }
                }
            } else {
                null
            }
            val entry = if (result.isNullOrEmpty()) null else Saved(System.currentTimeMillis(), result)
            if (entry != null) {
                saved[genre] = entry
                persist(app)
            }
            request.complete(entry)
            return entry
        } catch (error: Throwable) {
            request.complete(null)
            throw error
        } finally {
            inFlight.remove(genre, request)
        }
    }

    /** [restore] on a background thread, for callers on the main thread. */
    private suspend fun restoreOffMain(context: Context) {
        if (!restored.get()) kotlinx.coroutines.withContext(Dispatchers.IO) { restore(context) }
    }

    /** Reads the saved categories once per process, and moves covers from the earlier store. */
    private fun restore(context: Context) {
        if (!restored.compareAndSet(false, true)) return
        val app = context.applicationContext
        runCatching {
            val file = File(app.filesDir, FILE)
            if (file.isFile) {
                val root = JSONObject(file.readBytes().decodeToString())
                for (genre in root.keys()) {
                    val item = root.optJSONObject(genre) ?: continue
                    val list = item.optJSONArray("items") ?: continue
                    val entries = ArrayList<LibraryEntry>(list.length())
                    for (i in 0 until list.length()) {
                        val p = list.optJSONObject(i) ?: continue
                        entries += LibraryEntry(
                            spotifyId = p.optString("id"),
                            name = p.optString("name"),
                            subtitle = p.optString("subtitle"),
                            coverUri = p.optString("cover"),
                            isPlaylist = true,
                        )
                    }
                    if (entries.isNotEmpty()) saved.putIfAbsent(genre, Saved(item.optLong("at"), entries))
                }
            }
        }.onFailure { Log.d(TAG, "Saved browse categories unreadable: ${it.message}") }
        // The earlier store kept only cover addresses; they are dropped, because the next unmetered
        // warm-up saves full categories.
        runCatching { app.deleteSharedPreferences(OLD_PREFS) }
    }

    /** Writes the saved categories to disk. */
    @Synchronized
    private fun persist(context: Context) {
        runCatching {
            val root = JSONObject()
            for ((genre, entry) in saved) {
                val list = JSONArray()
                entry.items.forEach { p ->
                    list.put(JSONObject().put("id", p.spotifyId).put("name", p.name).put("subtitle", p.subtitle).put("cover", p.coverUri))
                }
                root.put(genre, JSONObject().put("at", entry.at).put("items", list))
            }
            val file = File(context.filesDir, FILE)
            val temp = File(context.filesDir, "$FILE.tmp")
            temp.writeText(root.toString())
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        }.onFailure { Log.d(TAG, "Browse categories not saved: ${it.message}") }
    }
}

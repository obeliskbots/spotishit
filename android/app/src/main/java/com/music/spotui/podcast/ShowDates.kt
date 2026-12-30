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

package com.music.spotui.podcast

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.music.spotui.data.api.SpotifyTokenProvider
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * When the latest episode of each followed podcast came out, for the order "Recently updated" of
 * the Library.
 *
 * The dates are kept on the device. They come from the episode lists the app reads anyway
 * ([note]) and from the account's "What's New" feed, which names the new episodes of all followed
 * podcasts in one answer ([refresh]). A podcast is asked for by itself only when its date is not
 * known, or when the feed does not reach back to the time its date was last read.
 */
object ShowDates {
    private const val TAG = "ShowDates"
    private const val PREFS = "spotishit_podcasts"
    private const val KEY = "show_dates"
    private const val REFRESH_MS = 5L * 60_000L
    /** Without a feed, dates are read again after this time. */
    private const val ALONE_MS = 24L * 60L * 60_000L
    /** Podcasts asked for at the same time. */
    private const val AT_ONCE = 4

    /** [latest] is the release time of the latest episode, 0 without episodes; [readAt] when that was known to be so. */
    internal data class Entry(val latest: Long, val readAt: Long)

    private val entries = MutableStateFlow<Map<String, Entry>>(emptyMap())
    private val _latest = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** The release time of the latest known episode by show id, in milliseconds. */
    val latest: StateFlow<Map<String, Long>> = _latest

    @Volatile
    private var loaded = false

    @Volatile
    private var feedReadAt = 0L

    /** When a podcast was last asked for by itself, so one that cannot be read is not asked for at every visit. */
    private val asked = ConcurrentHashMap<String, Long>()

    /** The request for the new episodes of all followed podcasts; tests replace it. */
    @Volatile
    internal var feedSource: suspend () -> Result<List<SpotifyEpisodeDetails>> = { Spotify.newEpisodes() }

    /** The request for the newest episode of one podcast; tests replace it. */
    @Volatile
    internal var showSource: suspend (showId: String) -> Result<List<SpotifyEpisodeDetails>> =
        { Spotify.showEpisodePage(it, 0, 1).map { page -> page.items } }

    /** Whether the account can be asked; tests replace it. */
    @Volatile
    internal var signedIn: suspend (Context) -> Boolean = { SpotifyTokenProvider.ensureToken(it) }

    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    /** [shows] with the podcast whose episode is the newest first; those without a known date keep their order at the end. */
    fun order(shows: List<ShowInfo>, latest: Map<String, Long>): List<ShowInfo> =
        shows.sortedByDescending { latest[it.id] ?: 0L }

    /** Takes over the dates of the first page of [showId]'s episodes, which was read for another purpose. */
    internal fun note(context: Context, showId: String, episodes: List<EpisodeInfo>) {
        if (Podcasts.followed.value?.any { it.id == showId } != true) return
        val app = context.applicationContext
        load(app)
        put(mapOf(showId to Entry(episodes.maxOfOrNull { timeOf(it.releaseDate) } ?: 0L, clock())))
        store(app)
    }

    /** Brings the dates of the followed podcasts up to date, at most once every five minutes. */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        load(app)
        val shows = Podcasts.followed.value.orEmpty().map { it.id }
        if (shows.isEmpty()) return@withContext
        val now = clock()
        // Times ahead of now were noted while the device had a wrong date, and count as long ago.
        val due = now - feedReadAt !in 0 until REFRESH_MS
        if (!due && shows.all { it in entries.value }) return@withContext
        if (!signedIn(app)) return@withContext
        var feed = false
        if (due) {
            // Noted after the answer: a read that ends because its page was left is repeated at the next visit.
            feedSource().also { feedReadAt = now }.onSuccess { feed = fromFeed(shows, it, now) }
                .onFailure { Log.w(TAG, "new episodes not read: ${it.message}") }
        }
        val alone = shows.filter { id ->
            val entry = entries.value[id]
            // After an answer of the feed, a date it did not confirm may be out of date.
            val open = entry == null || entry.readAt != now && (feed || now - entry.readAt !in 0 until ALONE_MS)
            open && now - (asked[id] ?: 0L) !in 0 until REFRESH_MS
        }
        val slots = Semaphore(AT_ONCE)
        coroutineScope {
            alone.map { id ->
                async {
                    slots.withPermit {
                        showSource(id).also { asked[id] = now }
                            .onSuccess { items -> put(mapOf(id to Entry(items.maxOfOrNull { timeOf(it.releaseDate) } ?: 0L, now))) }
                            .onFailure { Log.w(TAG, "latest episode of $id not read: ${it.message}") }
                    }
                }
            }.awaitAll()
        }
        store(app)
    }

    /**
     * Takes over the dates of [episodes], the feed. A podcast it does not name has had no episode
     * since the oldest one in it, so the known date stands when it was read later than that.
     * Returns false for an empty feed, which says nothing.
     */
    private fun fromFeed(shows: List<String>, episodes: List<SpotifyEpisodeDetails>, now: Long): Boolean {
        val oldest = episodes.map { timeOf(it.releaseDate) }.filter { it > 0L }.minOrNull() ?: return false
        val named = episodes.groupBy { it.showId }.mapValues { (_, of) -> of.maxOf { timeOf(it.releaseDate) } }
        val known = entries.value
        put(shows.mapNotNull { id ->
            val before = known[id]
            val latest = named[id]
            when {
                latest != null -> id to Entry(maxOf(latest, before?.latest ?: 0L), now)
                before != null && before.readAt > oldest -> id to before.copy(readAt = now)
                else -> null
            }
        }.toMap())
        return true
    }

    @Synchronized
    private fun put(changed: Map<String, Entry>) {
        entries.update { it + changed }
        _latest.value = entries.value.mapValues { it.value.latest }
    }

    /** The time of the ISO 8601 date [iso], or 0 when it cannot be read. */
    private fun timeOf(iso: String): Long =
        runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrDefault(0L)

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads the stored dates once. */
    internal fun load(app: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val read = runCatching {
                val stored = JSONObject(prefs(app).getString(KEY, null) ?: "{}")
                put(stored.keys().asSequence().associateWith { id ->
                    stored.getJSONArray(id).let { Entry(it.getLong(0), it.getLong(1)) }
                } + entries.value)
            }
            if (read.isSuccess) loaded = true
        }
    }

    /** Stores the dates of the podcasts that are followed; the others are read again when they are followed. */
    @Synchronized
    private fun store(app: Context) {
        val followed = Podcasts.followed.value.orEmpty().mapTo(HashSet()) { it.id }
        val out = JSONObject()
        entries.value.forEach { (id, e) -> if (id in followed) out.put(id, JSONArray().put(e.latest).put(e.readAt)) }
        prefs(app).edit().putString(KEY, out.toString()).apply()
    }

    /** Starts over as after a new start of the app; only for tests. */
    internal fun forgetForTests() {
        loaded = false
        feedReadAt = 0L
        asked.clear()
        entries.value = emptyMap()
        _latest.value = emptyMap()
    }
}

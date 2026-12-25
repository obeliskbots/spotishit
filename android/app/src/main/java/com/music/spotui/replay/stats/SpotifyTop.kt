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
package com.music.spotui.replay.stats

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.replay.compat.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The signed-in account's top artists and songs as Spotify ranks them, for the "On Spotify"
 * section of Replay.
 *
 * These are Spotify's figures, kept apart from everything Spotishit counts: Spotify returns a
 * ranking for a time range, with no listening time and no play counts, so the section shows
 * ranks only and never adds anything to Replay's minutes or plays.
 *
 * Spotify offers three time ranges, which do not match Replay's periods exactly; [rangeFor]
 * picks the nearest one and the page names it. Results are kept in memory and in a small file
 * for [MAX_AGE_MS], so opening Replay does not ask again each time. Every failure (no sign-in,
 * no connection, a refused request) leaves the section out without a message.
 */
object SpotifyTop {

    /** A Spotify time range, with the name the web player's query uses for it. */
    enum class Range(val query: String) {
        /** About the last four weeks. */
        SHORT("SHORT_TERM"),

        /** About the last six months. */
        MEDIUM("MID_TERM"),

        /** About the last year. */
        LONG("LONG_TERM"),
    }

    /** One ranked artist. */
    @Serializable
    data class Artist(val id: String, val name: String, val art: String? = null)

    /** One ranked song. */
    @Serializable
    data class Track(
        val id: String,
        val title: String,
        val artist: String,
        val artistId: String? = null,
        val album: String? = null,
        val albumId: String? = null,
        val art: String? = null,
        val durationMs: Long = 0,
    ) {
        /** The song in Replay's track shape, so it can be played from the page. */
        fun toSong(): Song = Song(
            videoId = id,
            title = title,
            artist = artist,
            thumbnailUrl = art,
            artistId = artistId,
            albumId = albumId,
            albumName = album,
            durationMs = durationMs,
        )
    }

    /**
     * Spotify's ranking for [range], fetched at [fetchedAt] for the account [account] (a one-way
     * hash of the session, the key the app's other account caches use).
     */
    @Serializable
    data class Top(
        val range: Range,
        val artists: List<Artist>,
        val tracks: List<Track>,
        val fetchedAt: Long,
        val account: String = "",
    ) {
        val isEmpty: Boolean get() = artists.isEmpty() && tracks.isEmpty()
    }

    @Serializable
    private data class Stored(val tops: List<Top> = emptyList())

    private val held = ConcurrentHashMap<Range, Top>()
    private val lock = Mutex()

    @Volatile
    private var loaded = false

    private val accountGenerationState = MutableStateFlow(HomeCache.generation())

    /**
     * The account data generation ([HomeCache.generation]) after the latest sign-in,
     * sign-out or switch. A ranking on screen that was loaded under an earlier value belongs to
     * another account and is not shown (see [shown]).
     */
    val accountGeneration: StateFlow<Long> = accountGenerationState.asStateFlow()

    init {
        HomeCache.addRetireListener(Runnable { accountGenerationState.value = HomeCache.generation() })
    }

    /**
     * The ranking to show for [range]: [top] when it was loaded under the account generation
     * [now] ([loadedFor] is the generation read when it was asked for) and is for [range] and not
     * empty, otherwise null.
     */
    fun shown(top: Top?, loadedFor: Long, now: Long, range: Range): Top? =
        top?.takeIf { loadedFor == now && it.range == range && !it.isEmpty }

    /** The Spotify range shown beside [period]. */
    fun rangeFor(period: ReplayPeriod): Range = when (period) {
        ReplayPeriod.THIS_WEEK, ReplayPeriod.THIS_MONTH -> Range.SHORT
        ReplayPeriod.THIS_YEAR -> Range.MEDIUM
        ReplayPeriod.ALL_TIME -> Range.LONG
    }

    /**
     * Spotify's ranking for [range], from the cache when it is recent, otherwise asked for.
     * Returns the older copy, or null, when the request fails.
     *
     * The account is read when the call starts and checked again after the lock is taken,
     * after the token request, and before the answer is saved or returned. A ranking asked for
     * across a sign-in, sign-out or language change is neither stored under the previous
     * account nor returned to the screen.
     */
    suspend fun get(context: Context, range: Range): Top? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val scope = runCatching { HomeCache.scope(app) }.getOrNull() ?: return@withContext null
        val account = scope.key
        if (account.isBlank()) return@withContext null
        val current = { HomeCache.isCurrent(app, account, scope.generation) }
        lock.withLock {
            if (!current()) return@withLock null
            load(app)
            val cached = held[range]?.takeIf { it.account == account }
            val now = System.currentTimeMillis()
            if (cached != null && now - cached.fetchedAt in 0 until MAX_AGE_MS) return@withLock cached
            val fresh = fetch(app, range, now, current)?.copy(account = account)
            if (!current()) return@withLock null
            if (fresh != null) {
                held[range] = fresh
                save(app)
            }
            fresh ?: cached
        }
    }

    /**
     * Asks Spotify. Returns null without a message when the account is not available, or when
     * [current] turns false after the token request (another account signed in).
     */
    private suspend fun fetch(context: Context, range: Range, now: Long, current: () -> Boolean): Top? {
        if (!SpotifyTokenProvider.ensureToken(context)) return null
        if (!current()) return null
        val content = Spotify.userTopContent(range.query, artistLimit = LIMIT, trackLimit = LIMIT)
            .getOrElse { error ->
                Log.i(TAG, "Spotify top content unavailable: ${error.javaClass.simpleName}")
                return null
            }
        return Top(
            range = range,
            artists = content.artists.filter { it.id.isNotBlank() && it.name.isNotBlank() }.map { artist ->
                Artist(
                    id = artist.id,
                    name = artist.name,
                    art = artist.images.maxByOrNull { it.width ?: 0 }?.url?.takeIf { it.isNotBlank() },
                )
            },
            tracks = content.tracks.filter { it.id.isNotBlank() && it.name.isNotBlank() }.map { track ->
                Track(
                    id = track.id,
                    title = track.name,
                    artist = track.artists.joinToString(", ") { it.name }.ifBlank { "" },
                    artistId = track.artists.firstOrNull()?.id?.takeIf { it.isNotBlank() },
                    album = track.album?.name?.takeIf { it.isNotBlank() },
                    albumId = track.album?.id?.takeIf { it.isNotBlank() },
                    art = track.album?.images?.maxByOrNull { it.width ?: 0 }?.url?.takeIf { it.isNotBlank() },
                    durationMs = track.durationMs.toLong(),
                )
            },
            fetchedAt = now,
        )
    }

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val file = file(context)
        if (!file.isFile) return
        runCatching { json.decodeFromString(Stored.serializer(), file.readText()) }
            .getOrNull()
            ?.tops
            ?.forEach { held[it.range] = it }
    }

    private fun save(context: Context) {
        runCatching {
            val file = file(context)
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(json.encodeToString(Stored.serializer(), Stored(held.values.toList())))
            if (!temporary.renameTo(file)) {
                file.delete()
                temporary.renameTo(file)
            }
        }
    }

    private fun file(context: Context) = File(context.filesDir, FILE)

    private val json = Json { ignoreUnknownKeys = true }

    private const val TAG = "ReplaySpotifyTop"
    private const val FILE = "replay-spotify-top.json"
    private const val LIMIT = 10

    /** How long a ranking is shown before it is asked for again: six hours. */
    private const val MAX_AGE_MS = 6 * 60 * 60 * 1000L
}

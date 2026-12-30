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
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.lyrics.ResourceMap
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Synced lyrics for the lyrics display.
 *
 * [fetch] consults two sources in order. For a track whose Spotify id was
 * registered with [registerTracks], Spotify's color-lyrics request is tried
 * first. Otherwise, or when that request yields nothing, LRCLIB (lrclib.net) is
 * queried with an exact lookup and a fuzzy search running concurrently, then a
 * title-only search.
 *
 * Results and misses are kept in a bounded in-memory cache keyed by title and
 * artist. A miss is retried after [MISS_RETRY_MS], and so are lyrics that stand in
 * for Spotify's own because its server did not answer.
 */
object LyricsApi {
    private const val BASE = "https://lrclib.net/api"

    /** User-Agent sent with LRCLIB requests, as that service asks clients to identify themselves. */
    private const val UA = "SpotuiSpotifyClone (https://github.com/)"

    // A "not found" is often a timeout or a flaky connection rather than a fact,
    // so a cached miss is only trusted for this long.
    private class Miss(val at: Long = System.currentTimeMillis(), val standIn: Lyrics? = null)
    private const val MISS_RETRY_MS = 120_000L

    /** Lyrics results and misses ([Miss]) keyed by the cache key, bounded to 24 entries. */
    @Suppress("UNCHECKED_CAST")
    private val cache = ResourceMap.create(24) as ConcurrentHashMap<String, Any> // Lyrics | Miss

    /** The pauses between requests for Spotify's lyrics while its server fails, for all songs together. */
    private val spotifyPause = RetryPause(longArrayOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L, 300_000L))
    private val prefetchScope =
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private fun cacheKey(title: String, artist: String) =
        // The whole title: "Song" and "Song - Live" are different recordings with different timing.
        "${title.trim().lowercase()}|${artist.substringBefore(",").trim().lowercase()}"

    // Removes decorations that LRCLIB titles usually omit, such as
    // "Song - 2011 Remaster", "Song (feat. X)" or "Song [Bonus Track]".
    private val featTag = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val bracketTag = Regex("""\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private fun cleanTitle(title: String): String {
        val base = title.substringBefore(" - ")
        // Both patterns need an opening bracket; a title without one is returned as it is.
        if ('(' !in base && '[' !in base) return base.trim()
        return base
            .replace(featTag, "")
            .replace(bracketTag, "")
            .trim()
    }

    /** Now Playing, the lyrics page and the lock screen ask for the playing song within a second of each other. */
    private val spotifyAnswer = SharedFetch<Lyrics>()

    /** How many songs of the queues set last are known by their Spotify track id. */
    private const val TRACK_IDS = 256

    // Maps a cache key to the Spotify track id of the matching queue entry. The
    // mapping is filled by [trackId] and bounded to [TRACK_IDS] entries.
    private val trackIds: ConcurrentHashMap<String, String> =
        ResourceMap.create(TRACK_IDS) as ConcurrentHashMap<String, String>

    /** The songs of queues that are not in [trackIds] yet, the newest last. Guarded by itself. */
    private val waiting = ArrayDeque<List<SongsModel>>()

    /**
     * Keeps the songs that have a Spotify track id, so that [fetch] can try
     * Spotify's lyrics for them. Songs without an id or a title are skipped.
     *
     * This runs on the main thread for every queue that is set. A cache key takes
     * several regular expressions, so the keys are made by [trackId] when lyrics
     * are asked for, which the phone's interface does not do here.
     */
    fun registerTracks(songs: List<SongsModel>) {
        val known = songs.filter { it.spotifyTrackId.isNotBlank() && it.title.isNotBlank() }.takeLast(TRACK_IDS)
        if (known.isEmpty()) return
        synchronized(waiting) {
            waiting.addLast(known)
            // An older queue is dropped once the newer ones fill the mapping by themselves.
            while (waiting.sumOf { it.size } - waiting.first().size >= TRACK_IDS) waiting.removeFirst()
        }
    }

    /** The Spotify track id of the song with this title and artist among the queues set last. */
    internal fun trackId(title: String, artist: String): String? = trackId(cacheKey(title, artist))

    private fun trackId(key: String): String? = synchronized(trackIds) {
        while (true) {
            // Held only for this, so a queue that is being set never waits for the keys.
            val songs = synchronized(waiting) { waiting.removeFirstOrNull() } ?: break
            for (song in songs) trackIds[cacheKey(song.title, song.singer)] = song.spotifyTrackId
        }
        trackIds[key] ?: run {
            // Keep exact recordings distinct. A simplified title is usable only when
            // the recent queues identify a single recording by this artist.
            val wanted = lookupKey(key)
            var match: String? = null
            for ((registered, id) in trackIds) {
                if (lookupKey(registered) != wanted) continue
                if (match != null && match != id) return@synchronized null
                match = id
            }
            match
        }
    }

    private val editionSuffix = Regex("""(?i)\s+-\s+(?:\d{4}\s+)?(?:remaster(?:ed)?|live|mono|stereo|radio edit)(?:\s+\d{4})?$""")

    private fun lookupKey(key: String): String {
        val title = key.substringBeforeLast('|').replace(editionSuffix, "")
            .replace(featTag, "").replace(bracketTag, "").trim()
        return title + "|" + key.substringAfterLast('|')
    }

    /**
     * Starts [fetch] in the background for a track, unless its lyrics are already
     * cached or a miss is still within the retry interval. Call when playback starts.
     */
    fun prefetch(title: String, artist: String, album: String, durationSec: Int = 0) {
        if (title.isBlank()) return
        val cached = cache[cacheKey(title, artist)]
        if (cached is Lyrics) return
        if (cached is Miss && System.currentTimeMillis() - cached.at < MISS_RETRY_MS) return
        prefetchScope.launch { runCatching { fetch(title, artist, album, durationSec) } }
    }

    /**
     * Returns synced lyrics for a track, or plain lyrics when no synced version
     * exists. Returns null when no source has lyrics or when a recent miss is
     * still cached. Cached results are returned without a request.
     */
    suspend fun fetch(title: String, artist: String, album: String, durationSec: Int): Lyrics? {
        val key = cacheKey(title, artist)
        when (val cached = cache[key]) {
            is Lyrics -> return cached
            is Miss -> if (System.currentTimeMillis() - cached.at < MISS_RETRY_MS) return cached.standIn
        }

        val primaryArtist = artist.substringBefore(",").trim()
        val cleaned = cleanTitle(title)

        // 1) Spotify's own color-lyrics — the exact synced lyrics the official app
        //    shows, keyed by track id, so no title/artist matching can go wrong.
        // 2) LRCLIB fallback: exact get + fuzzy search fired CONCURRENTLY, then a
        //    title-only search. Serial fallbacks used to stack 3 × 5s timeouts.
        val fromSpotify = fromSpotify(key)
        // Read before the slower lookups, during which Spotify may answer for another song.
        val spotifyFailed = fromSpotify == null && trackIds[key] != null && spotifyPause.failing()
        val result = fromSpotify ?: kotlinx.coroutines.coroutineScope {
            val exact = async(kotlinx.coroutines.Dispatchers.IO) {
                getExact(cleaned, primaryArtist, album, durationSec)
            }
            val fuzzy = async(kotlinx.coroutines.Dispatchers.IO) {
                search(cleaned, primaryArtist, durationSec)
            }
            exact.await()
                ?: fuzzy.await()
                ?: searchTitleOnly(cleaned, primaryArtist, durationSec)
        }
        cache[key] = result?.takeUnless { spotifyFailed } ?: Miss(standIn = result)
        return result
    }

    /**
     * Requests Spotify's color-lyrics for the track registered under [key]. Returns
     * null when no track id is registered, when the request fails, or when the
     * response has no lines.
     */
    suspend fun fromSpotify(key: String): Lyrics? {
        val trackId = trackId(key) ?: return null
        return fromSpotifyTrack(com.music.spotui.MyApplication.instance, trackId)
    }

    /** Fetches Spotify lyrics for Spicy's background worker using the selected track ID. */
    @JvmStatic
    fun spotifyForSpicy(context: Context, trackId: String): Lyrics? = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeoutOrNull(20_000) { fromSpotifyTrack(context, trackId) }
    }

    private suspend fun fromSpotifyTrack(context: Context, trackId: String): Lyrics? {
        if (spotifyPause.running()) return null
        // The web token expires hourly — refresh before hitting color-lyrics.
        runCatching {
            SpotifyTokenProvider.ensureToken(context)
        }
        return spotifyAnswer.load(trackId) {
            com.metrolist.spotify.Spotify.lyrics(trackId).map { sp ->
                Lyrics(lines = sp.lines.map { LyricLine(it.startMs, it.words) }, synced = sp.synced)
            }
        }.onSuccess { spotifyPause.over() }
            .onFailure {
                Log.d("LyricsApi", "spotify lyrics miss for $trackId: ${it.message}")
                noteFailure(context, it)
            }
            .getOrNull()?.takeIf { it.lines.isNotEmpty() }
    }

    /** A failing server ends the requests for a while; an answer about the song does not. */
    private fun noteFailure(context: Context, error: Throwable) {
        val failed = PlaybackRecoveryPolicy.isServerFailure(error) || PlaybackRecoveryPolicy.isNetworkThrowable(error)
        if (!failed) spotifyPause.over() else if (!NetworkNotice.isOffline(context)) spotifyPause.failed()
    }

    /** Exact lookup on LRCLIB by title, artist and optionally album and duration. */
    fun getExact(title: String, artist: String, album: String, durationSec: Int): Lyrics? {
        val url = buildString {
            append("$BASE/get?")
            append("track_name=").append(enc(title))
            append("&artist_name=").append(enc(artist))
            if (album.isNotBlank()) append("&album_name=").append(enc(album))
            if (durationSec > 0) append("&duration=").append(durationSec)
        }
        val body = lrclib(url) ?: return null
        return runCatching { parse(JSONObject(body)) }.getOrNull()
    }

    /** Fuzzy search on LRCLIB by title and artist. */
    fun search(title: String, artist: String, durationSec: Int): Lyrics? =
        searchUrl("$BASE/search?track_name=${enc(title)}&artist_name=${enc(artist)}", null, durationSec)

    /**
     * Title-only search, used when the artist is spelled differently on LRCLIB
     * (transliterations, "feat." in the artist field, and similar). Candidates
     * whose artist loosely matches the requested artist are preferred, so that
     * lyrics for a different recording are less likely to be returned.
     */
    fun searchTitleOnly(title: String, artist: String, durationSec: Int): Lyrics? =
        searchUrl("$BASE/search?track_name=${enc(title)}", artist, durationSec)

    private fun searchUrl(url: String, preferArtist: String?, durationSec: Int): Lyrics? {
        val body = lrclib(url) ?: return null
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return null
        if (arr.length() == 0) return null
        // Prefer the candidate whose duration is closest, that has synced lyrics,
        // and (for title-only searches) whose artist loosely matches ours.
        var best: JSONObject? = null
        var bestScore = Long.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hasSynced = !o.optString("syncedLyrics").isNullOrBlank()
            val dur = o.optInt("duration", 0)
            val diff = if (durationSec > 0 && dur > 0) kotlin.math.abs(dur - durationSec).toLong() else 0L
            val artistMismatch = if (preferArtist != null) {
                val candidate = o.optString("artistName").lowercase()
                val ours = preferArtist.lowercase()
                if (candidate.contains(ours) || ours.contains(candidate)) 0 else 500_000
            } else 0
            val score = diff + (if (hasSynced) 0 else 100_000) + artistMismatch
            if (score < bestScore) { bestScore = score; best = o }
        }
        return best?.let { runCatching { parse(it) }.getOrNull() }
    }

    private fun parse(o: JSONObject): Lyrics? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, synced = true)
        }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() } ?: return null
        val lines = plain.split("\n").map { LyricLine(0L, it) }
        return Lyrics(lines, synced = false)
    }

    // LRC: each line is "[mm:ss.xx] text" (a line may carry multiple timestamps).
    private val lrcTag = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private fun parseLrc(lrc: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in lrc.split("\n")) {
            val tags = lrcTag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val text = raw.substring(tags.last().range.last + 1).trim()
            for (m in tags) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.take(3).toLong()
                }
                out.add(LyricLine(min * 60_000 + sec * 1_000 + ms, text))
            }
        }
        return out.sortedBy { it.timeMs }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Reads an address of LRCLIB and returns its answer, or null; tests replace it. */
    @Volatile
    internal var lrclib: (String) -> String? = ::httpGet

    private fun httpGet(spec: String): String? = runCatching {
        val conn = (URL(spec).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode != 200) {
                Log.d("LyricsApi", "HTTP ${conn.responseCode} for $spec")
                return null
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }.getOrElse { Log.e("LyricsApi", "request failed", it); null }
}

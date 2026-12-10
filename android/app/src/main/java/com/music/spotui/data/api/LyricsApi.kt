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

import android.util.Log
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.lyrics.ResourceMap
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
 * artist. A miss is retried after [MISS_RETRY_MS].
 */
object LyricsApi {
    private const val BASE = "https://lrclib.net/api"

    /** User-Agent sent with LRCLIB requests, as that service asks clients to identify themselves. */
    private const val UA = "SpotuiSpotifyClone (https://github.com/)"

    // A "not found" is often a timeout or a flaky connection rather than a fact,
    // so a cached miss is only trusted for this long.
    private class Miss(val at: Long = System.currentTimeMillis())
    private const val MISS_RETRY_MS = 120_000L

    /** Lyrics results and misses ([Miss]) keyed by the cache key, bounded to 24 entries. */
    @Suppress("UNCHECKED_CAST")
    private val cache = ResourceMap.create(24) as ConcurrentHashMap<String, Any> // Lyrics | Miss
    private val prefetchScope =
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private fun cacheKey(title: String, artist: String) =
        "${cleanTitle(title).lowercase()}|${artist.substringBefore(",").trim().lowercase()}"

    // Removes decorations that LRCLIB titles usually omit, such as
    // "Song - 2011 Remaster", "Song (feat. X)" or "Song [Bonus Track]".
    private val featTag = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val bracketTag = Regex("""\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private fun cleanTitle(title: String) =
        title.substringBefore(" - ")
            .replace(featTag, "")
            .replace(bracketTag, "")
            .trim()

    // Maps a cache key to the Spotify track id of the matching queue entry. The
    // mapping is filled by [registerTracks] and bounded to 256 entries.
    private val trackIds: ConcurrentHashMap<String, String> =
        ResourceMap.create(256) as ConcurrentHashMap<String, String>


    /**
     * Records the Spotify track id of each song that has one, so that [fetch] can
     * try Spotify's lyrics for it. Songs without an id or a title are skipped.
     */
    fun registerTracks(songs: List<com.music.spotui.data.entity.SongsModel>) {
        for (s in songs) {
            if (s.spotifyTrackId.isNotBlank() && s.title.isNotBlank()) {
                trackIds[cacheKey(s.title, s.singer)] = s.spotifyTrackId
            }
        }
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
            is Miss -> if (System.currentTimeMillis() - cached.at < MISS_RETRY_MS) return null
        }

        val primaryArtist = artist.substringBefore(",").trim()
        val cleaned = cleanTitle(title)

        // 1) Spotify's own color-lyrics — the exact synced lyrics the official app
        //    shows, keyed by track id, so no title/artist matching can go wrong.
        // 2) LRCLIB fallback: exact get + fuzzy search fired CONCURRENTLY, then a
        //    title-only search. Serial fallbacks used to stack 3 × 5s timeouts.
        val result = fromSpotify(key) ?: kotlinx.coroutines.coroutineScope {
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
        cache[key] = result ?: Miss()
        return result
    }

    /**
     * Requests Spotify's color-lyrics for the track registered under [key]. Returns
     * null when no track id is registered, when the request fails, or when the
     * response has no lines.
     */
    suspend fun fromSpotify(key: String): Lyrics? {
        val trackId = trackIds[key] ?: return null
        // The web token expires hourly — refresh before hitting color-lyrics.
        runCatching {
            SpotifyTokenProvider.ensureToken(com.music.spotui.MyApplication.instance)
        }
        return com.metrolist.spotify.Spotify.lyrics(trackId).fold(
            onSuccess = { sp ->
                Lyrics(
                    lines = sp.lines.map { LyricLine(it.startMs, it.words) },
                    synced = sp.synced,
                )
            },
            onFailure = {
                Log.d("LyricsApi", "spotify lyrics miss for $trackId: ${it.message}")
                null
            },
        )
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
        val body = httpGet(url) ?: return null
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
        val body = httpGet(url) ?: return null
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

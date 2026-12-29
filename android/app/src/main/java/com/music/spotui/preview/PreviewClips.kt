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
package com.music.spotui.preview

import android.content.Context
import android.net.Uri
import android.util.Log
import com.music.spotui.net.SharedHttp
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * Finds the 30-second preview clip of a song. The public embed page of the track in Spotify's
 * catalogue comes first: it names the clip of exactly that track, the cover's background colour
 * and the release date, and answers in about a fifth of a second. Apple's iTunes Search API and
 * Deezer's public search follow for tracks without a clip there. None of them needs an account;
 * only the track id, or the song's title and artist, are sent, never anything about the listener.
 *
 * Results are kept in `files/preview-clips.json`: catalogue clips for 30 days (their addresses
 * name the file's content), iTunes clips for 7 days, Deezer clips for 2 hours (their addresses
 * carry an expiry) and songs without a clip for 1 day. The file is written at most every few
 * seconds and when the feed closes.
 */
object PreviewClips {
    private const val TAG = "SpotishitPreview"
    private const val FILE = "preview-clips.json"
    private const val MAX_ENTRIES = 1_500
    private const val SPOTIFY_KEEP_MS = 30L * 24 * 60 * 60 * 1000
    private const val ITUNES_KEEP_MS = 7L * 24 * 60 * 60 * 1000
    private const val DEEZER_KEEP_MS = 2L * 60 * 60 * 1000
    private const val MISS_KEEP_MS = 24L * 60 * 60 * 1000
    private const val SAVE_DELAY_MS = 8_000L

    /** The source name of clips from the catalogue's embed page. */
    const val SPOTIFY = "Spotify"

    /**
     * A clip: its address, the catalogue it came from, the cover's background colour (ARGB, or 0
     * when unknown) and the release year (or 0).
     */
    data class Clip(val url: String, val source: String, val color: Int = 0, val year: Int = 0)

    private data class Entry(val url: String, val source: String, val color: Int, val year: Int, val savedAt: Long)

    private val client by lazy {
        SharedHttp.base.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .build()
    }

    private val memory = ConcurrentHashMap<String, Entry>()
    private val dirty = AtomicBoolean(false)
    private val saveScheduled = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var loaded = false

    /** The clip of [song] kept from an earlier lookup, without a request; null when none is kept. */
    fun cached(context: Context, song: ReelItem): Clip? {
        if (!loaded) return null
        val entry = memory[song.id] ?: return null
        if (entry.url.isEmpty() || !fresh(entry, System.currentTimeMillis())) return null
        return Clip(entry.url, entry.source, entry.color, entry.year)
    }

    /** Keeps the clip [url] of the song [id], learned from the preview feed service. */
    fun keep(context: Context, id: String, url: String) {
        val now = System.currentTimeMillis()
        val old = memory[id]
        if (old != null && old.url.isNotEmpty() && fresh(old, now)) return
        memory[id] = Entry(url, SPOTIFY, old?.color ?: 0, old?.year ?: 0, now)
        scheduleSave(context)
    }

    /** The preview clip of [song], or null when no source has one. */
    suspend fun find(context: Context, song: ReelItem): Clip? = withContext(Dispatchers.IO) {
        load(context)
        val key = song.id
        val now = System.currentTimeMillis()
        memory[key]?.let { entry ->
            if (fresh(entry, now)) return@withContext entry.takeIf { it.url.isNotEmpty() }?.let { Clip(it.url, it.source, it.color, it.year) }
        }
        var failed = false
        fun look(name: String, lookup: () -> Clip?): Clip? =
            runCatching(lookup).onFailure { failed = true; Log.d(TAG, "$name failed: ${it.message}") }.getOrNull()
        val found = look("catalogue clip lookup") { spotify(song.id) }
            ?: look("iTunes search") { iTunes(song) }
            ?: look("Deezer search") { deezer(song) }
        // A lookup that failed, as without a connection, says nothing about the song: ask again next time.
        if (found == null && failed) return@withContext null
        memory[key] = Entry(found?.url.orEmpty(), found?.source.orEmpty(), found?.color ?: 0, found?.year ?: 0, now)
        scheduleSave(context)
        found
    }

    private fun fresh(entry: Entry, now: Long): Boolean = isFresh(entry.source, entry.savedAt, now)

    /** Whether a clip of [source] kept at [savedAt] still counts at [now]. One from the future was kept under a wrong date. */
    internal fun isFresh(source: String, savedAt: Long, now: Long): Boolean {
        val keep = when (source) {
            "" -> MISS_KEEP_MS
            SPOTIFY -> SPOTIFY_KEEP_MS
            "Deezer" -> DEEZER_KEEP_MS
            else -> ITUNES_KEEP_MS
        }
        return now - savedAt in 0 until keep
    }

    private fun spotify(id: String): Clip? {
        if (!ReelItem.validId(id)) return null
        val request = Request.Builder().url("https://open.spotify.com/embed/track/$id").header("Accept", "text/html").build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            return parseEmbed(response.body.string())
        }
    }

    private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val PREVIEW_URL = Regex(""""audioPreview":\{"url":"(https://p\.scdn\.co/mp3-preview/[A-Za-z0-9]+)[^"]*"""")

    /**
     * The clip named by an embed page, with the cover's tinted background colour and the release
     * year when the page carries them. Returns null when the page names no clip or says the track
     * cannot be played.
     */
    fun parseEmbed(html: String): Clip? {
        val data = NEXT_DATA.find(html)?.groupValues?.get(1)
        val entity = data?.let {
            runCatching {
                JSONObject(it).optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
                    ?.optJSONObject("data")?.optJSONObject("entity")
            }.getOrNull()
        }
        if (entity == null) {
            val url = PREVIEW_URL.find(html)?.groupValues?.get(1) ?: return null
            return Clip(url, SPOTIFY)
        }
        if (entity.has("isPlayable") && !entity.optBoolean("isPlayable", true)) return null
        val url = entity.optJSONObject("audioPreview")?.optString("url").orEmpty()
        if (!url.startsWith("https://")) return null
        val identity = entity.optJSONObject("visualIdentity")
        val tint = identity?.optJSONObject("backgroundTintedBase") ?: identity?.optJSONObject("backgroundBase")
        val color = tint?.let {
            (0xFF shl 24) or (it.optInt("red").coerceIn(0, 255) shl 16) or (it.optInt("green").coerceIn(0, 255) shl 8) or
                it.optInt("blue").coerceIn(0, 255)
        } ?: 0
        val year = entity.optJSONObject("releaseDate")?.optString("isoString")?.take(4)?.toIntOrNull() ?: 0
        return Clip(url, SPOTIFY, color, year)
    }

    private fun iTunes(song: ReelItem): Clip? {
        val country = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
        val url = Uri.parse("https://itunes.apple.com/search").buildUpon()
            .appendQueryParameter("term", "${PreviewMatch.leadArtist(song.artist)} ${PreviewMatch.core(song.title)}")
            .appendQueryParameter("media", "music")
            .appendQueryParameter("entity", "song")
            .appendQueryParameter("limit", "15")
            .appendQueryParameter("country", country)
            .build().toString()
        val json = get(url) ?: return null
        val results = json.optJSONArray("results") ?: return null
        val candidates = (0 until results.length()).mapNotNull { i ->
            val item = results.optJSONObject(i) ?: return@mapNotNull null
            PreviewMatch.Candidate(
                title = item.optString("trackName"),
                artist = item.optString("artistName"),
                durationMs = item.optLong("trackTimeMillis"),
                url = item.optString("previewUrl").takeIf { it.startsWith("https://") }.orEmpty(),
            )
        }
        return PreviewMatch.best(candidates, song.title, song.artist, song.durationMs.toLong())?.let { Clip(it.url, "iTunes") }
    }

    private fun deezer(song: ReelItem): Clip? {
        val query = "artist:\"${PreviewMatch.leadArtist(song.artist)}\" track:\"${PreviewMatch.core(song.title)}\""
        val url = Uri.parse("https://api.deezer.com/search").buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("limit", "15")
            .build().toString()
        val json = get(url) ?: return null
        val data = json.optJSONArray("data") ?: return null
        val candidates = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            PreviewMatch.Candidate(
                title = item.optString("title"),
                artist = item.optJSONObject("artist")?.optString("name").orEmpty(),
                durationMs = item.optLong("duration") * 1000L,
                url = item.optString("preview").takeIf { it.startsWith("https://") }.orEmpty(),
            )
        }
        return PreviewMatch.best(candidates, song.title, song.artist, song.durationMs.toLong())?.let { Clip(it.url, "Deezer") }
    }

    private fun get(url: String): JSONObject? {
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            val text = response.body.string()
            return runCatching { JSONObject(text) }.getOrNull()
        }
    }

    /** Reads the kept results once; call it off the main thread. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val file = File(context.filesDir, FILE)
        if (file.isFile) {
            runCatching {
                val root = JSONObject(file.readText())
                for (key in root.keys()) {
                    val item = root.optJSONObject(key) ?: continue
                    memory[key] = Entry(item.optString("u"), item.optString("s"), item.optInt("c"), item.optInt("y"), item.optLong("t"))
                }
            }
        }
        loaded = true
    }

    private fun scheduleSave(context: Context) {
        dirty.set(true)
        if (!saveScheduled.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            delay(SAVE_DELAY_MS)
            saveScheduled.set(false)
            flush(app)
        }
    }

    /** Writes the kept results now when they changed. */
    @Synchronized
    fun flush(context: Context) {
        if (!dirty.getAndSet(false)) return
        runCatching {
            val newest = memory.entries.sortedByDescending { it.value.savedAt }.take(MAX_ENTRIES)
            val root = JSONObject()
            newest.forEach { (key, e) ->
                val row = JSONObject().put("u", e.url).put("s", e.source).put("t", e.savedAt)
                if (e.color != 0) row.put("c", e.color)
                if (e.year != 0) row.put("y", e.year)
                root.put(key, row)
            }
            if (memory.size > MAX_ENTRIES) {
                val keep = newest.mapTo(HashSet()) { it.key }
                memory.keys.retainAll(keep)
            }
            val file = File(context.filesDir, FILE)
            val temp = File(context.filesDir, "$FILE.tmp")
            temp.writeText(root.toString())
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }
}

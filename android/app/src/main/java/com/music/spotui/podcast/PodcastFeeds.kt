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
import android.util.Xml
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.text.Normalizer
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

/**
 * Finds a podcast episode in the show's public RSS feed, for episodes whose catalog entry names
 * no publisher file.
 *
 * Most shows publish the same episodes in an RSS feed that podcast apps read. The feed address is
 * looked up once per show in Apple's public podcast directory (`itunes.apple.com/search`) and
 * stored on the device. The feed is then read from the top, newest episode first, until the
 * episode is found by its title, or by its release date and length when the titles differ. The
 * episode's enclosure is the publisher's own audio file, which the player streams directly.
 */
internal object PodcastFeeds {
    private const val TAG = "PodcastFeeds"
    private const val PREFS = "spotishit_podcasts"
    private const val FEED_PREFIX = "feed_"
    private const val INDEX_TTL_MS = 30L * 60_000L
    private const val MISS_TTL_MS = 6L * 60L * 60_000L

    // Feed indexes kept at once; each can hold hundreds of episodes.
    private const val MAX_INDEXES = 8
    private const val MAX_FEEDS_TRIED = 2
    private const val USER_AGENT = "Spotishit podcast player"

    /** One episode read from a feed. [key] is the normalized title. */
    data class Entry(
        val key: String,
        val url: String,
        val type: String,
        val publishedMs: Long,
        val durationSec: Long,
    )

    /** A directory result: the show's name, its publisher and its feed address. */
    data class Listing(val name: String, val artist: String, val feedUrl: String)

    /** The part of a feed read so far. [complete] is true when the whole feed was read. */
    private class Index(val entries: List<Entry>, val complete: Boolean, val at: Long)

    private val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val indexes = ConcurrentHashMap<String, Index>()

    /** Episodes no feed of their show has, and when that was found. */
    private val misses = ConcurrentHashMap<String, Long>()

    /** The address of the directory; replaced by tests. */
    internal var directory = "https://itunes.apple.com/search"

    /**
     * The audio address and a format name ("MP3", "AAC") for [episode], or null when no feed of
     * the show has it. Runs network requests and must be called off the main thread.
     *
     * @throws IOException when the directory or a feed gave no answer, so nothing is known yet
     */
    @Throws(IOException::class)
    fun find(context: Context, episode: SpotifyEpisodeDetails): Pair<String, String>? {
        val show = episode.showName.trim()
        if (show.isEmpty() || episode.name.isBlank()) return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val storeKey = FEED_PREFIX + episode.showId.ifBlank { normalize(show) }
        val stored = prefs.getString(storeKey, null)?.takeIf { it.startsWith("http") }
        var unanswered: IOException? = null
        fun look(feed: String): Entry? = try {
            lookIn(feed, episode)
        } catch (e: IOException) {
            unanswered = e
            null
        }
        if (stored != null) {
            look(stored)?.let { return it.url to formatOf(it) }
        }
        // One episode that is in no feed says nothing about the others of its show.
        val missKey = "$storeKey/${episode.id}"
        val missAt = misses[missKey]
        val missed = missAt != null && System.currentTimeMillis() - missAt < MISS_TTL_MS
        val feeds = if (missed) emptyList() else pickFeeds(show, listings(show)).filter { it != stored }
        for (feed in feeds.take(MAX_FEEDS_TRIED)) {
            val entry = look(feed) ?: continue
            prefs.edit().putString(storeKey, feed).apply()
            Log.i(TAG, "episode ${episode.id} found in the feed of \"$show\"")
            return entry.url to formatOf(entry)
        }
        unanswered?.let { throw it }
        if (missed) return null
        val now = System.currentTimeMillis()
        misses.values.removeIf { now - it >= MISS_TTL_MS }
        misses[missKey] = now
        Log.i(TAG, "episode ${episode.id} not found in any feed of \"$show\" (${feeds.size} tried)")
        return null
    }

    /**
     * Looks for [episode] in the cached part of [feed], reading the feed again when needed. A feed
     * that is gone or cannot be read as one does not have the episode.
     */
    @Throws(IOException::class)
    private fun lookIn(feed: String, episode: SpotifyEpisodeDetails): Entry? {
        val target = Target.of(episode)
        val now = System.currentTimeMillis()
        val cached = indexes[feed]?.takeIf { now - it.at < INDEX_TTL_MS }
        if (cached != null) {
            if (cached.complete) return match(target, cached.entries)
            // Only the first part of the feed was read: an entry that is merely alike, such as the
            // next day's episode of a daily show, may stand before the one that is meant.
            cached.entries.firstOrNull { isExact(target, it) }?.let { return it }
        }
        return runCatching { read(feed, target) }
            .onFailure { Log.w(TAG, "feed not read: ${it.message}") }
            .onFailure { if (it is IOException) throw it }
            .getOrNull()
    }

    /** Reads [feed] from the top and stops at the first entry that matches [target]. */
    private fun read(feed: String, target: Target): Entry? {
        val request = Request.Builder().url(feed).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            if (response.code >= 500 || response.code == 429) throw IOException("feed HTTP ${response.code}")
            if (!response.isSuccessful) throw IllegalStateException("feed HTTP ${response.code}")
            val body = response.body ?: throw IllegalStateException("empty feed")
            val entries = ArrayList<Entry>()
            var found: Entry? = null
            val complete = parse(body.byteStream()) { entry ->
                entries += entry
                if (isExact(target, entry)) {
                    found = entry
                    false
                } else {
                    true
                }
            }
            keep(feed, Index(entries, complete, System.currentTimeMillis()))
            return found ?: if (complete) match(target, entries) else null
        }
    }

    /**
     * Stores [index] for [feed]. Expired indexes are dropped and only the [MAX_INDEXES] most
     * recent are kept, since the time limit is otherwise checked only when a feed is read again.
     */
    private fun keep(feed: String, index: Index) {
        indexes.values.removeIf { index.at - it.at >= INDEX_TTL_MS }
        indexes[feed] = index
        while (indexes.size > MAX_INDEXES) {
            val oldest = indexes.entries.minByOrNull { it.value.at } ?: break
            indexes.remove(oldest.key, oldest.value)
        }
    }

    /**
     * Parses RSS items from [input] and passes each to [onEntry] until it returns false. Returns
     * true when the end of the feed was reached.
     */
    private fun parse(input: InputStream, onEntry: (Entry) -> Boolean): Boolean {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        var inItem = false
        var title = ""
        var url = ""
        var type = ""
        var published = ""
        var duration = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "item" -> {
                        inItem = true
                        title = ""; url = ""; type = ""; published = ""; duration = ""
                    }
                    "title" -> if (inItem && title.isEmpty()) title = parser.nextText().orEmpty()
                    "enclosure" -> if (inItem) {
                        url = parser.getAttributeValue(null, "url").orEmpty()
                        type = parser.getAttributeValue(null, "type").orEmpty()
                    }
                    "pubDate" -> if (inItem) published = parser.nextText().orEmpty()
                    "itunes:duration" -> if (inItem) duration = parser.nextText().orEmpty()
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "item" && inItem) {
                inItem = false
                if (url.startsWith("http") && title.isNotBlank()) {
                    val entry = Entry(normalize(title), url.trim(), type.trim(), parseDate(published), parseDuration(duration))
                    if (!onEntry(entry)) return false
                }
            }
            event = parser.next()
        }
        return true
    }

    /** Searches Apple's podcast directory for shows named like [show]. */
    @Throws(IOException::class)
    private fun listings(show: String): List<Listing> {
        val term = URLEncoder.encode(show, "UTF-8")
        val country = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
        val countries = if (country.equals("US", ignoreCase = true)) listOf("US") else listOf(country, "US")
        val found = ArrayList<Listing>()
        var refused = 0
        for (code in countries) {
            val url = "$directory?media=podcast&entity=podcast&limit=10&country=$code&term=$term"
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    refused = response.code
                    return@use
                }
                val results = JSONObject(response.body?.string().orEmpty()).optJSONArray("results") ?: return@use
                for (i in 0 until results.length()) {
                    val o = results.optJSONObject(i) ?: continue
                    val feed = o.optString("feedUrl")
                    if (feed.startsWith("http") && found.none { it.feedUrl == feed }) {
                        found += Listing(o.optString("collectionName"), o.optString("artistName"), feed)
                    }
                }
            }
            if (pickFeeds(show, found).isNotEmpty()) return found
        }
        if (refused != 0) throw IOException("directory HTTP $refused")
        return found
    }

    /** The episode being looked for, reduced to the values that are compared. */
    data class Target(val key: String, val publishedMs: Long, val durationSec: Long) {
        companion object {
            fun of(episode: SpotifyEpisodeDetails) = Target(
                normalize(episode.name),
                parseIsoDate(episode.releaseDate),
                episode.durationMs / 1000L,
            )
        }
    }

    /** Feeds of directory results whose name matches [show], the closest names first. */
    fun pickFeeds(show: String, listings: List<Listing>): List<String> {
        val wanted = normalize(show)
        if (wanted.isEmpty()) return emptyList()
        val exact = listings.filter { normalize(it.name) == wanted }
        val close = listings.filter { l ->
            val name = normalize(l.name)
            name != wanted && name.length >= 4 && (name.contains(wanted) || wanted.contains(name))
        }
        return (exact + close).map { it.feedUrl }.distinct()
    }

    private fun isExact(target: Target, entry: Entry): Boolean =
        target.key.isNotEmpty() && entry.key == target.key

    /**
     * The entry that is [target]: the same normalized title, else the same release day and
     * length, else a title that contains the other released within a week.
     */
    fun match(target: Target, entries: List<Entry>): Entry? {
        entries.firstOrNull { isExact(target, it) }?.let { return it }
        val dayMs = 24L * 60L * 60_000L
        if (target.publishedMs > 0L && target.durationSec > 0L) {
            entries
                .filter { it.publishedMs > 0L && abs(it.publishedMs - target.publishedMs) <= 2 * dayMs }
                .filter { it.durationSec > 0L && abs(it.durationSec - target.durationSec) <= max(120L, target.durationSec / 25L) }
                .minByOrNull { abs(it.publishedMs - target.publishedMs) }
                ?.let { return it }
        }
        if (target.key.length >= 12) {
            entries.firstOrNull { e ->
                e.key.length >= 12 && (e.key.contains(target.key) || target.key.contains(e.key)) &&
                    (target.publishedMs <= 0L || e.publishedMs <= 0L || abs(e.publishedMs - target.publishedMs) <= 7 * dayMs)
            }?.let { return it }
        }
        return null
    }

    private val ACCENTS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** Lower case letters and digits separated by single spaces; accents and punctuation are dropped. */
    fun normalize(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(ACCENTS, "")
            .lowercase(Locale.ROOT)
            .replace("&", " and ")
        return plain.replace(NON_WORD, " ").trim()
    }

    /** Seconds from an itunes:duration value ("2117", "35:17" or "1:02:03"); 0 when unknown. */
    fun parseDuration(text: String): Long {
        val parts = text.trim().split(':').map { it.trim().toDoubleOrNull() ?: return 0L }
        if (parts.isEmpty() || parts.size > 3) return 0L
        return parts.fold(0.0) { total, part -> total * 60.0 + part }.toLong()
    }

    /** Milliseconds from an RSS pubDate such as "Thu, 10 Dec 2026 09:00:00 -0000"; 0 when unknown. */
    fun parseDate(text: String): Long {
        val value = text.trim()
        if (value.isEmpty()) return 0L
        for (pattern in RSS_DATES) {
            val format = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val position = ParsePosition(0)
            val date = runCatching { format.parse(value, position) }.getOrNull()
            if (date != null && position.index > 0) return date.time
        }
        return 0L
    }

    /** Milliseconds from an ISO 8601 date ("2026-12-10T09:00:00Z" or "2026-12-10"); 0 when unknown. */
    fun parseIsoDate(text: String): Long {
        val value = text.trim()
        if (value.isEmpty()) return 0L
        for (pattern in ISO_DATES) {
            val format = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val position = ParsePosition(0)
            val date = runCatching { format.parse(value, position) }.getOrNull()
            if (date != null && position.index >= 10) return date.time
        }
        return 0L
    }

    private fun formatOf(entry: Entry): String {
        val type = entry.type.lowercase(Locale.ROOT)
        val path = entry.url.substringBefore('?').lowercase(Locale.ROOT)
        return when {
            type.contains("mpeg") || path.endsWith(".mp3") -> "MP3"
            type.contains("mp4") || type.contains("m4a") || type.contains("aac") || path.endsWith(".m4a") -> "AAC"
            type.contains("ogg") || path.endsWith(".ogg") || path.endsWith(".opus") -> "OGG"
            else -> "Audio"
        }
    }

    private val RSS_DATES = listOf(
        "EEE, d MMM yyyy HH:mm:ss Z",
        "EEE, d MMM yyyy HH:mm:ss z",
        "EEE, d MMM yyyy HH:mm Z",
        "d MMM yyyy HH:mm:ss Z",
        "EEE, d MMM yyyy",
    )

    private val ISO_DATES = listOf(
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ssX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSX",
        "yyyy-MM-dd",
    )
}

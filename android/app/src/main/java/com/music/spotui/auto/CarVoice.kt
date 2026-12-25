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

package com.music.spotui.auto

import java.text.Normalizer
import java.util.Locale

/**
 * Reads a spoken play request ("play my running playlist", "shuffle Liked Songs", "play Blinding
 * Lights by The Weeknd on Spotishit") as the voice assistant passes it to the media session, and
 * matches names in the listener's library against it.
 *
 * The assistant sends the words after "play" as a query, sometimes with a media focus (playlist,
 * album, artist, song) and separate title, artist, album and playlist fields. Both are used: the
 * fields when present, and the wording of the query otherwise.
 */
object CarVoice {

    /** What the request names. */
    enum class Kind { ANY, SONG, ALBUM, ARTIST, PLAYLIST, LIKED, DOWNLOADS, PODCAST }

    /**
     * A parsed request: what to look for ([text]), what kind of item it names, whether the
     * listener asked for shuffle, and the artist named with a song ("<song> by <artist>").
     * [spoken] is the request without "play", the app name and the shuffle words; it is searched
     * as a whole when splitting at "by" was wrong ("Stand by Me"). An [ANY][Kind.ANY] request
     * with empty [text] asks for music in general ("play music").
     */
    data class Request(
        val text: String,
        val kind: Kind,
        val shuffle: Boolean,
        val artist: String = "",
        val spoken: String = text,
    )

    private const val FOCUS_PLAYLIST = "vnd.android.cursor.item/playlist"
    private const val FOCUS_ALBUM = "vnd.android.cursor.item/album"
    private const val FOCUS_ARTIST = "vnd.android.cursor.item/artist"
    private const val FOCUS_SONG = "vnd.android.cursor.item/audio"

    private val LEADING = Regex("^(please\\s+)?(play|put on|listen to|start playing|start)\\s+", RegexOption.IGNORE_CASE)
    private val APP_NAME = Regex("\\s+(on|in|from|using|with)\\s+(the\\s+)?spotishit(\\s+app)?$", RegexOption.IGNORE_CASE)
    private val SHUFFLE_LEADING = Regex("^(shuffle play|shuffle)\\s+", RegexOption.IGNORE_CASE)
    private val SHUFFLE_TRAILING = Regex(
        "\\s+(on shuffle|in shuffle|on shuffle mode|in shuffle mode|shuffled|randomly|in random order)$",
        RegexOption.IGNORE_CASE,
    )
    private val GENERAL = setOf("", "music", "some music", "something", "anything", "my music", "songs", "some songs")
    private val LIKED = setOf(
        "liked songs", "liked", "my liked songs", "my likes", "likes", "favorites", "favourites",
        "my favorites", "my favourites", "favorite songs", "favourite songs", "my favorite songs",
        "my favourite songs", "liked music", "my liked music", "saved songs", "my saved songs",
    )
    private val DOWNLOADS = setOf(
        "downloads", "my downloads", "downloaded songs", "my downloaded songs", "downloaded music",
        "offline songs", "my offline songs", "offline music",
    )
    private val PLAYLIST_LEADING = Regex("^(my\\s+|the\\s+)?playlist\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val PLAYLIST_TRAILING = Regex("^(my\\s+|the\\s+)?(.+?)\\s+playlist$", RegexOption.IGNORE_CASE)
    private val ALBUM_LEADING = Regex("^(the\\s+)?album\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val ALBUM_TRAILING = Regex("^(the\\s+)?(.+?)\\s+album$", RegexOption.IGNORE_CASE)
    private val ARTIST_LEADING = Regex("^(the\\s+)?artist\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val ARTIST_BY = Regex("^(songs|music|tracks|something)\\s+by\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val PODCAST_LEADING = Regex("^(the\\s+)?(podcast|show)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val PODCAST_TRAILING = Regex("^(the\\s+)?(.+?)\\s+podcast$", RegexOption.IGNORE_CASE)
    private val SONG_LEADING = Regex("^(the\\s+)?(song|track)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val SONG_BY = Regex("^(.+?)\\s+by\\s+(.+)$", RegexOption.IGNORE_CASE)

    /**
     * Parses the spoken [query] together with the assistant's [focus] (a media focus type) and
     * its separate [title], [artist], [album] and [playlist] fields, any of which may be null.
     */
    fun parse(
        query: String?,
        focus: String? = null,
        title: String? = null,
        artist: String? = null,
        album: String? = null,
        playlist: String? = null,
    ): Request {
        var text = query.orEmpty().trim().replace(Regex("\\s+"), " ")
        text = LEADING.replace(text, "")
        text = APP_NAME.replace(text, "").trim()
        var shuffle = false
        if (SHUFFLE_LEADING.containsMatchIn(text)) {
            shuffle = true
            text = SHUFFLE_LEADING.replace(text, "")
        }
        if (SHUFFLE_TRAILING.containsMatchIn(text)) {
            shuffle = true
            text = SHUFFLE_TRAILING.replace(text, "")
        }
        text = text.trim()
        if (text.equals("shuffle", ignoreCase = true)) {
            shuffle = true
            text = ""
        }

        // The fields the assistant filled in name the item more exactly than the words.
        when (focus) {
            FOCUS_PLAYLIST -> playlist?.takeIf { it.isNotBlank() }?.let { return Request(it.trim(), Kind.PLAYLIST, shuffle) }
            FOCUS_ALBUM -> album?.takeIf { it.isNotBlank() }?.let {
                return Request(it.trim(), Kind.ALBUM, shuffle, artist.orEmpty().trim())
            }
            FOCUS_ARTIST -> artist?.takeIf { it.isNotBlank() }?.let { return Request(it.trim(), Kind.ARTIST, shuffle) }
            FOCUS_SONG -> title?.takeIf { it.isNotBlank() }?.let {
                return Request(it.trim(), Kind.SONG, shuffle, artist.orEmpty().trim())
            }
        }

        val lower = text.lowercase(Locale.ROOT)
        if (lower in GENERAL) return Request("", Kind.ANY, shuffle)
        if (lower in LIKED) return Request("", Kind.LIKED, shuffle)
        if (lower in DOWNLOADS) return Request("", Kind.DOWNLOADS, shuffle)

        PLAYLIST_LEADING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.PLAYLIST, shuffle) }
        PLAYLIST_TRAILING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.PLAYLIST, shuffle) }
        PODCAST_LEADING.matchEntire(text)?.let { return Request(it.groupValues[3].trim(), Kind.PODCAST, shuffle) }
        PODCAST_TRAILING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.PODCAST, shuffle) }
        ALBUM_LEADING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.ALBUM, shuffle) }
        ALBUM_TRAILING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.ALBUM, shuffle) }
        ARTIST_LEADING.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.ARTIST, shuffle) }
        ARTIST_BY.matchEntire(text)?.let { return Request(it.groupValues[2].trim(), Kind.ARTIST, shuffle) }
        SONG_LEADING.matchEntire(text)?.let { match ->
            val rest = match.groupValues[3].trim()
            SONG_BY.matchEntire(rest)?.let {
                return Request(it.groupValues[1].trim(), Kind.SONG, shuffle, it.groupValues[2].trim(), rest)
            }
            return Request(rest, Kind.SONG, shuffle)
        }
        SONG_BY.matchEntire(text)?.let {
            return Request(it.groupValues[1].trim(), Kind.SONG, shuffle, it.groupValues[2].trim(), text)
        }

        return when (focus) {
            FOCUS_PLAYLIST -> Request(text, Kind.PLAYLIST, shuffle)
            FOCUS_ALBUM -> Request(text, Kind.ALBUM, shuffle)
            FOCUS_ARTIST -> Request(text, Kind.ARTIST, shuffle)
            FOCUS_SONG -> Request(text, Kind.SONG, shuffle)
            else -> Request(text, Kind.ANY, shuffle)
        }
    }

    /**
     * Lower case, accents removed, "&" read as "and", punctuation dropped, single spaces, and a
     * leading "my" or "the" removed, so "My Road-Trip Mix!" and "road trip mix" compare equal.
     */
    fun normalize(value: String): String {
        val folded = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        return folded.removePrefix("my ").removePrefix("the ").trim()
    }

    /**
     * How well [name] answers the spoken [query], from 0 (unrelated) to 100 (the same words).
     * Equal names score 100; a name that starts with the query at a word boundary 90; a name that
     * contains the query as whole words 80; a query that starts with the name 75, because it can
     * name something else as well ("Love Me Like You Do" beside a playlist "Love"); a name holding
     * every word of the query 70; otherwise up to 50 by the share of query words it holds.
     */
    fun score(query: String, name: String): Int {
        val q = normalize(query)
        val n = normalize(name)
        if (q.isEmpty() || n.isEmpty()) return 0
        if (q == n) return 100
        if (n.startsWith("$q ")) return 90
        if (" $n ".contains(" $q ")) return 80
        if (q.startsWith("$n ")) return 75
        val queryWords = q.split(' ').toSet()
        val nameWords = n.split(' ').toSet()
        val held = queryWords.count { it in nameWords }
        if (held == queryWords.size) return 70
        return held * 50 / queryWords.size
    }

    /** The index of the best match for [query] among [names] that scores at least [minimum], or -1. */
    fun best(query: String, names: List<String>, minimum: Int = 70): Int {
        var bestIndex = -1
        var bestScore = minimum - 1
        names.forEachIndexed { index, name ->
            val value = score(query, name)
            if (value > bestScore) {
                bestScore = value
                bestIndex = index
            }
        }
        return bestIndex
    }
}

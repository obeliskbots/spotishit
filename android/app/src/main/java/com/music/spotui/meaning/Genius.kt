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
package com.music.spotui.meaning

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** What Genius has to say about one song. */
data class SongMeaning(
    val hit: GeniusHit,
    val about: String,
    val notes: List<GeniusNote>,
    val url: String,
)

/** The outcome of a lookup. */
sealed class MeaningResult {
    /** Genius has a page for the song. */
    data class Found(val meaning: SongMeaning) : MeaningResult()

    /** Genius has no page that matches the song. */
    object NotFound : MeaningResult()

    /** Genius could not be reached or answered with an error. */
    data class Failed(val reason: String) : MeaningResult()
}

/**
 * Reads song descriptions and line annotations from genius.com's public web API: the search that
 * genius.com's own search box uses, the song record (its "About" text) and the song's annotated
 * lyric fragments. No account or key is needed. The requests carry a plain user agent naming the
 * app.
 */
object Genius {

    private const val BASE = "https://genius.com/api"
    private const val USER_AGENT = "Spotishit"
    private const val MAX_NOTES = 150

    /** Finds the song and reads its description and annotations. Blocking; call off the main thread. */
    fun lookup(title: String, artist: String): MeaningResult {
        if (title.isBlank()) return MeaningResult.NotFound
        var failure: String? = null
        var hit: GeniusHit? = null
        for (query in GeniusMatch.queries(title, artist)) {
            val hits = try {
                search(query)
            } catch (e: IOException) {
                failure = e.message ?: "network error"
                continue
            }
            hit = GeniusMatch.best(hits, title, artist)
            if (hit != null) break
        }
        val found = hit ?: return failure?.let { MeaningResult.Failed(it) } ?: MeaningResult.NotFound
        return try {
            val song = get("$BASE/songs/${found.id}?text_format=plain")
            val about = parseAbout(song)
            val notes = referents(found.id)
            MeaningResult.Found(SongMeaning(found, about, notes, found.url))
        } catch (e: IOException) {
            MeaningResult.Failed(e.message ?: "network error")
        }
    }

    /** The song hits of a search. */
    fun search(query: String): List<GeniusHit> {
        val body = get("$BASE/search/multi?q=" + URLEncoder.encode(query, "UTF-8"))
        return parseSearch(body)
    }

    private fun referents(songId: Long): List<GeniusNote> {
        val out = ArrayList<GeniusNote>()
        var page = 1
        while (page <= 3 && out.size < MAX_NOTES) {
            val body = get("$BASE/referents?song_id=$songId&text_format=plain&per_page=50&page=$page")
            val (notes, more) = parseReferents(body)
            out += notes
            if (!more) break
            page++
        }
        return out.take(MAX_NOTES)
    }

    internal fun parseSearch(body: String): List<GeniusHit> {
        val sections = JSONObject(body).optJSONObject("response")?.optJSONArray("sections") ?: return emptyList()
        val out = ArrayList<GeniusHit>()
        for (i in 0 until sections.length()) {
            val section = sections.optJSONObject(i) ?: continue
            if (section.optString("type") != "song") continue
            val hits = section.optJSONArray("hits") ?: continue
            for (j in 0 until hits.length()) {
                val result = hits.optJSONObject(j)?.optJSONObject("result") ?: continue
                val id = result.optLong("id", 0L)
                if (id <= 0L) continue
                out += GeniusHit(
                    id = id,
                    title = result.optString("title"),
                    artist = result.optString("artist_names").ifBlank {
                        result.optJSONObject("primary_artist")?.optString("name").orEmpty()
                    },
                    path = result.optString("path"),
                    url = result.optString("url"),
                    art = result.optString("song_art_image_thumbnail_url"),
                )
            }
        }
        return out
    }

    /** The song's "About" text, or empty when Genius has none ("?" is its placeholder). */
    internal fun parseAbout(body: String): String {
        val song = JSONObject(body).optJSONObject("response")?.optJSONObject("song") ?: return ""
        val text = song.optJSONObject("description")?.optString("plain").orEmpty().trim()
        return if (text == "?" || text.isBlank()) "" else text
    }

    /** The annotations of one page of referents, and whether another page follows. */
    internal fun parseReferents(body: String): Pair<List<GeniusNote>, Boolean> {
        val response = JSONObject(body).optJSONObject("response") ?: return emptyList<GeniusNote>() to false
        val referents = response.optJSONArray("referents") ?: JSONArray()
        val out = ArrayList<GeniusNote>()
        for (i in 0 until referents.length()) {
            val referent = referents.optJSONObject(i) ?: continue
            if (referent.optBoolean("is_description")) continue
            // Lines after the first often begin with a space.
            val fragment = referent.optString("fragment").lines().joinToString("\n") { it.trim() }.trim()
            val annotation = referent.optJSONArray("annotations")?.optJSONObject(0) ?: continue
            val state = annotation.optString("state")
            if (state == "rejected" || annotation.optBoolean("deleted")) continue
            val text = annotation.optJSONObject("body")?.optString("plain").orEmpty().trim()
            if (fragment.isEmpty() || text.isEmpty() || text == "?") continue
            out += GeniusNote(
                fragment = fragment,
                body = text,
                accepted = referent.optString("classification") == "accepted" || state == "accepted",
                verified = annotation.optBoolean("verified") || referent.optString("classification") == "verified",
                votes = annotation.optInt("votes_total", 0),
            )
        }
        val more = !response.isNull("next_page") && response.optInt("next_page", 0) > 0 ||
            referents.length() >= 50
        return out to more
    }

    private fun get(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 6_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("Genius answered $code")
            return connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }
}

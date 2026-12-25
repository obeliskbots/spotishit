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

package com.music.spotui.additions

import android.net.Uri
import com.music.spotui.net.SharedHttp
import com.music.spotui.playlistedit.AddCandidate
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Searches the songs of Apple Music through Apple's public iTunes Search service, which needs no
 * account. It describes songs and has no full-length audio; see [EngineSongs.isDescribed].
 */
internal object AppleMusicCatalog {
    private const val MOST_SONGS = 50

    private val client by lazy {
        SharedHttp.base.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    }

    /** The songs that match [text] in the listener's country. Blocking. */
    fun search(text: String): List<AddCandidate> {
        val country = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
        val url = Uri.parse("https://itunes.apple.com/search").buildUpon()
            .appendQueryParameter("term", text)
            .appendQueryParameter("media", "music")
            .appendQueryParameter("entity", "song")
            .appendQueryParameter("limit", MOST_SONGS.toString())
            .appendQueryParameter("country", country)
            .build().toString()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("the catalog answered ${response.code}")
            return parse(response.body.string())
        }
    }

    /** The songs of the answer [json]. A recording that is on several albums is listed once. */
    internal fun parse(json: String): List<AddCandidate> {
        val rows = JSONObject(json).optJSONArray("results") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::candidate) }
            .distinctBy { listOf(it.title.lowercase(Locale.ROOT), it.artists.lowercase(Locale.ROOT), it.durationMs / 2_000, it.explicit) }
    }

    private fun candidate(row: JSONObject): AddCandidate? {
        val id = row.optLong("trackId")
        val title = row.optString("trackName")
        if (id <= 0L || title.isBlank() || row.optString("kind") != "song") return null
        val address = EngineSongs.catalogAddress(EngineSongs.APPLE_MUSIC, id.toString())
        return AddCandidate(
            id = address,
            title = title,
            artists = row.optString("artistName"),
            cover = row.optString("artworkUrl100").replace("100x100", "600x600"),
            durationMs = row.optInt("trackTimeMillis"),
            explicit = row.optString("trackExplicitness") == "explicit",
            album = row.optString("collectionName"),
            address = address,
        )
    }
}

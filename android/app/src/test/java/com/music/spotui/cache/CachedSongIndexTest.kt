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

package com.music.spotui.cache

import com.music.spotui.data.entity.SongsModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stored details of songs streamed by extensions, which name the Cached list's rows. */
class CachedSongIndexTest {
    @Test
    fun aSongSurvivesTheRoundTrip() {
        val song = SongsModel(
            id = 42, title = "Run", album = "Human", singer = "OneRepublic", coverUri = "https://i.example/c.jpg",
            url = "Run OneRepublic", spotifyTrackId = "6KL88T4Ma4ABXqzgUoEwkd", explicit = true, durationMs = 211_000,
        )
        val back = CachedSongIndex.fromJson(JSONObject(CachedSongIndex.toJson(song).toString()))!!
        assertEquals(song.title, back.title)
        assertEquals(song.singer, back.singer)
        assertEquals(song.album, back.album)
        assertEquals(song.coverUri, back.coverUri)
        assertEquals(song.url, back.url)
        assertEquals(song.spotifyTrackId, back.spotifyTrackId)
        assertEquals(song.id, back.id)
        assertEquals(song.explicit, back.explicit)
        assertEquals(song.durationMs, back.durationMs)
    }

    @Test
    fun anEntryWithoutTrackIdOrTitleIsSkipped() {
        assertNull(CachedSongIndex.fromJson(JSONObject().put("title", "Run")))
        assertNull(CachedSongIndex.fromJson(JSONObject().put("track", "6KL88T4Ma4ABXqzgUoEwkd")))
    }
}

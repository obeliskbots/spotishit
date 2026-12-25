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

package com.music.spotui.playlistedit

import android.app.Application
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that a song is not added to a playlist that holds it already. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongPlaylistsTest {
    private val app = RuntimeEnvironment.getApplication()

    @After
    fun forget() = HomeCache.playlistSongs.clear()

    private fun missing(playlists: List<String>, vararg songs: String) =
        runBlocking { SongPlaylists.missing(app, playlists, songs.toList()) }

    private fun row(track: String) = SongsModel(id = track.hashCode(), title = track, album = "", singer = "", coverUri = "", url = "", spotifyTrackId = track)

    @Test
    fun aPlaylistThatTheServiceNamedDoesNotGetTheSongAgain() {
        SongPlaylists.keep("named", setOf("gym", "road"))
        assertEquals(mapOf("gym" to emptyList(), "new" to listOf("named")), missing(listOf("gym", "new"), "named"))
    }

    @Test
    fun aChangeMadeInTheAppCounts() {
        SongPlaylists.keep("changed", setOf("gym"))
        SongPlaylists.changed("gym", listOf("changed"), present = false)
        SongPlaylists.changed("road", listOf("changed"), present = true)
        assertEquals(mapOf("gym" to listOf("changed"), "road" to emptyList()), missing(listOf("gym", "road"), "changed"))
    }

    @Test
    fun withoutAnAnswerTheSongsInMemoryCount() {
        HomeCache.playlistSongs["gym"] = listOf(row("one"), row("two"))
        assertEquals(mapOf("gym" to emptyList<String>()), missing(listOf("gym"), "one"))
        assertEquals(mapOf("gym" to listOf("three"), "new" to listOf("one", "three")), missing(listOf("gym", "new"), "one", "three"))
    }
}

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
package com.music.spotui.data.liked

import android.app.Application
import com.metrolist.spotify.SpotifyTags.Filter
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tags of Liked Songs: which songs a genre lists, which are still to be read, and their stored form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikedTagsTest {
    private val pop = "0000000000000000000pop"
    private val rock = "000000000000000000rock"
    private val both = "000000000000000000both"
    private val none = "000000000000000000none"
    private val new = "0000000000000000000new"

    private fun song(trackId: String) = SongsModel(trackId.hashCode(), trackId, "", "", "", "query $trackId").copy(spotifyTrackId = trackId)

    private val known = LikedTags(
        filters = listOf(Filter("Pop", "pop"), Filter("Rock & Roll", "rock")),
        language = "en-US,en;q=0.9",
        filtersAt = 5L,
        songs = mapOf(pop to listOf("pop", "happy"), rock to listOf("rock"), both to listOf("indie rock", "rock", "pop"), none to emptyList()),
        songsAt = 7L,
    )

    @Test
    fun aGenreListsItsSongsInTheirOrder() {
        val list = listOf(both, none, new, pop, rock).map(::song)
        assertEquals(listOf(both, pop), known.matching(list, "pop").map { it.spotifyTrackId })
        // A tag is matched as a whole: "indie rock" alone would not make a song "rock".
        assertEquals(listOf(both, rock), known.matching(list, "rock").map { it.spotifyTrackId })
        assertEquals(emptyList<SongsModel>(), known.matching(list, "jazz"))
    }

    @Test
    fun allSongsAreListedUntilTagsAreKnown() {
        val list = listOf(pop, rock).map(::song)
        val chosen = known.filters.first()
        assertEquals(list, LikedFilter.State(LikedTags(), chosen).of(list))
        assertEquals(list, LikedFilter.State(known, null).of(list))
        assertEquals(list.take(1), LikedFilter.State(known, chosen).of(list))
    }

    @Test
    fun onlySongsWithACatalogIdAreLookedUpAndEachOnce() {
        val list = listOf(pop, new, none, "", new).map(::song)
        assertEquals(listOf(new), known.missing(list))
    }

    @Test
    fun theStoredFormGivesTheSameValue() {
        assertEquals(known, LikedTags.fromJson(org.json.JSONObject(known.toJson().toString())))
        assertEquals(LikedTags(), LikedTags.fromJson(LikedTags().toJson()))
    }
}

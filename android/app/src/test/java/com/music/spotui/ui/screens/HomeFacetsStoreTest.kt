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
package com.music.spotui.ui.screens

import com.metrolist.spotify.models.SpotifyHomeChip
import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Tests how the Music, Podcasts and Audiobooks sections are written to and read from the offline catalog. */
class HomeFacetsStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val episode = FacetItem.Episode(
        "ep1", "Episode one", "The show", "https://i.example/ep.jpg", 1_800_000L, "2026-12-01", true,
        SongsModel(1, "Episode one", "The show", "Host", "https://i.example/ep.jpg", "spotify:episode:ep1", "ep1"),
    )

    private val sections = listOf(
        FacetSection("Shows", listOf(
            FacetItem.Show("s1", "A show", "Publisher", "https://i.example/s.jpg", false),
            FacetItem.Show("b1", "A book", "Author", "", true),
        )),
        FacetSection("Mixed", listOf(
            episode,
            FacetItem.Playlist("p1", "Mix", "For you", "https://i.example/p.jpg"),
            FacetItem.Album("Album", "Artist", "https://i.example/a.jpg"),
            FacetItem.Artist("ar1", "Artist", ""),
        )),
    )

    @Test
    fun sectionsSurviveARoundTrip() {
        val decoded = FacetJson.decode(FacetJson.encode(sections, 1234L))!!
        assertEquals(1234L, decoded.first)
        assertEquals(sections.map { it.title }, decoded.second.map { it.title })
        assertEquals(sections[0].items, decoded.second[0].items)
        val mixed = decoded.second[1].items
        assertEquals(sections[1].items.drop(1), mixed.drop(1))
        val restored = mixed[0] as FacetItem.Episode
        assertEquals(episode.copy(song = restored.song), restored)
        assertEquals("spotify:episode:ep1", restored.song.url)
        assertEquals("ep1", restored.song.spotifyTrackId)
    }

    @Test
    fun anotherVersionOrNothingIsIgnored() {
        assertNull(FacetJson.decode(FacetJson.encode(sections, 1L).put("version", 99)))
        assertNull(FacetJson.decode(FacetJson.encode(emptyList(), 1L)))
        assertTrue(FacetJson.decodeChips(FacetJson.encodeChips(listOf(SpotifyHomeChip("a", "Music"))).put("version", 99)).isEmpty())
    }

    @Test
    fun storedSectionsAndChipsAreReadBackPerAccount() {
        val cache = FeedSnapshotCache(folder.root)
        HomeFacets.saveChips(cache, "account-a", listOf(SpotifyHomeChip("c1", "Podcasts"), SpotifyHomeChip("", "Blank")))
        assertTrue(cache.saveExtra("account-a", "home-facet-podcasts", FacetJson.encode(sections, 42L)))

        val stored = HomeFacets.readStored(FeedSnapshotCache(folder.root), "account-a")
        assertEquals(listOf(SpotifyHomeChip("c1", "Podcasts")), stored.chips)
        assertEquals(setOf(HomeFacet.PODCASTS), stored.sections.keys)
        assertEquals(42L, stored.sections.getValue(HomeFacet.PODCASTS).first)

        val other = HomeFacets.readStored(cache, "account-b")
        assertTrue(other.chips.isEmpty() && other.sections.isEmpty())
    }

    @Test
    fun extraNamesAreChecked() {
        val cache = FeedSnapshotCache(folder.root)
        assertTrue(!cache.saveExtra("account-a", "../escape", org.json.JSONObject()))
        assertTrue(!cache.saveExtra("account-a", "Upper", org.json.JSONObject()))
        assertNull(cache.extra("account-a", "../escape"))
    }
}

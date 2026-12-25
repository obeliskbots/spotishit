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
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests how the home filter chips are matched to the feed's own chips. */
class HomeFacetsTest {
    @Test
    fun chipsAreMatchedByTheirLabels() {
        HomeFacets.rememberChips(
            listOf(SpotifyHomeChip("chip-music", "Music"), SpotifyHomeChip("chip-pod", "Podcasts & Shows")),
        )
        assertTrue(HomeFacets.hasChip(HomeFacet.MUSIC))
        assertTrue(HomeFacets.hasChip(HomeFacet.PODCASTS))
        assertFalse(HomeFacets.hasChip(HomeFacet.AUDIOBOOKS))
    }

    @Test
    fun translatedLabelsAreMatched() {
        HomeFacets.rememberChips(listOf(SpotifyHomeChip("a", "Hörbücher"), SpotifyHomeChip("b", "Música")))
        assertTrue(HomeFacets.hasChip(HomeFacet.AUDIOBOOKS))
        assertTrue(HomeFacets.hasChip(HomeFacet.MUSIC))
    }

    @Test
    fun episodeListsWithTheSameHeadingAreOne() {
        fun episode(n: Int) = FacetItem.Episode("e$n", "Episode $n", "Show", "c$n", 1L, "", true, SongsModel())
        val show = FacetItem.Show("s", "Show", "Publisher", "c", audiobook = false)
        val joined = HomeFacets.joined(
            listOf(
                FacetSection("Episodes to try", listOf(episode(1))),
                FacetSection("Shows to try", listOf(show)),
                FacetSection("Nothing", emptyList()),
                FacetSection("Episodes to try", listOf(episode(2), episode(1))),
                FacetSection("Shows to try", listOf(show.copy(id = "t", name = "Other"))),
            ),
        )
        assertEquals(listOf("Episodes to try", "Shows to try", "Shows to try"), joined.map { it.title })
        assertEquals(listOf("Episode 1", "Episode 2"), joined.first().items.map { it.name })
    }

    @Test
    fun anEmptyResponseKeepsTheKnownChips() {
        HomeFacets.rememberChips(listOf(SpotifyHomeChip("p", "Podcasts")))
        HomeFacets.rememberChips(emptyList())
        assertTrue(HomeFacets.hasChip(HomeFacet.PODCASTS))
    }
}

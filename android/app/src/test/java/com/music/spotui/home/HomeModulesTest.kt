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
package com.music.spotui.home

import com.music.spotui.data.entity.HomeItem
import com.music.spotui.home.HomeModules.Module
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HomeModulesTest {
    @Test
    fun aSavedOrderGetsMissingBlocksBackAtTheirPlace() {
        val saved = listOf(Module.SPOTIFY, Module.GREETING, Module.SHORTCUTS, Module.SPOTIFY)
        val order = HomeModules.normalise(saved)
        assertEquals(HomeModules.DEFAULT_ORDER.size, order.size)
        assertEquals(order.toSet().size, order.size)
        // Blocks the listener moved keep their places; Spotify's first row stays with its rows.
        assertEquals(listOf(Module.SPOTIFY_TOP, Module.NEW_RELEASES, Module.SPOTIFY), order.take(3))
        assertTrue(order.indexOf(Module.GREETING) < order.indexOf(Module.SHORTCUTS))
    }

    @Test
    fun theOldDefaultOrderPutsNewReleasesUnderSpotifysFirstRow() {
        val saved = listOf(
            Module.GREETING, Module.SHORTCUTS, Module.NEW_RELEASES, Module.SPOTIFY,
            Module.EXTENSIONS, Module.ORPHEON, Module.NOW_PLAYING,
        )
        assertEquals(HomeModules.DEFAULT_ORDER, HomeModules.normalise(saved))
        // New releases placed elsewhere stays there.
        val moved = HomeModules.normalise(listOf(Module.NEW_RELEASES, Module.GREETING, Module.SHORTCUTS, Module.SPOTIFY))
        assertEquals(Module.NEW_RELEASES, moved[0])
        assertEquals(moved.indexOf(Module.SPOTIFY_TOP) + 1, moved.indexOf(Module.SPOTIFY))
        // Hiding Spotify's rows in an older version hides the first row too.
        val old = HomeModules.decode("feed|greeting,shortcuts,new_releases,spotify|spotify|8")!!
        assertTrue(Module.SPOTIFY_TOP in old.hidden)
    }

    @Test
    fun anArrangementSurvivesEncoding() {
        for (preset in HomeModules.PRESETS) {
            val decoded = HomeModules.decode(preset.arrangement.encode())
            assertEquals(preset.name, preset.arrangement, decoded)
        }
        assertNull(HomeModules.decode("nonsense"))
        assertNull(HomeModules.decode("sideways|greeting||8"))
    }

    private val row = listOf("A", "B", "C", "D").map { HomeItem.Artist(it, "") }

    @Test
    fun likedSongsKeepsSpotifysPlaceAmongThePinnedTiles() {
        val spotify = row.toMutableList<HomeItem>().apply { add(1, HomeItem.LikedSongs) }
        assertEquals(spotify, HomeModules.DEFAULT.pinned(spotify))
        assertEquals(listOf(row[0], HomeItem.LikedSongs), HomeModules.DEFAULT.copy(tiles = 2).pinned(spotify))
        // A place past the last tile, and a row without Liked Songs.
        assertEquals(listOf(row[0], HomeItem.LikedSongs), HomeModules.DEFAULT.copy(tiles = 2).pinned(row + HomeItem.LikedSongs))
        assertEquals(listOf(HomeItem.LikedSongs) + row, HomeModules.DEFAULT.pinned(row))
        assertEquals(listOf<HomeItem>(HomeItem.LikedSongs), HomeModules.DEFAULT.pinned(emptyList()))
    }

    @Test
    fun hiddenLikedSongsLeavesItsTileToTheNextOne() {
        val hidden = HomeModules.DEFAULT.copy(tiles = 2, liked = false)
        assertEquals(row.take(2), hidden.pinned(listOf(HomeItem.LikedSongs) + row))
        assertEquals(hidden, HomeModules.decode(hidden.encode()))
        // Text written before the choice existed shows it.
        assertTrue(HomeModules.decode("feed|greeting,shortcuts||8")!!.liked)
    }

    @Test
    fun releaseAgeCountsWholeDays() {
        val today = LocalDate.of(2026, 12, 19)
        assertEquals(0L, releaseAge("2026-12-19", today))
        assertEquals(3L, releaseAge("2026-12-16T00:00:00Z", today))
        assertNull(releaseAge("2026", today))
    }
}

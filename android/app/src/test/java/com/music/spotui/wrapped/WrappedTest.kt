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
package com.music.spotui.wrapped

import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistOwner
import com.music.spotui.replay.stats.RankedEntry
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.replay.stats.ReplaySummary
import com.music.spotui.replay.stats.ReplayYearData
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the Wrapped weeks, year selection, playlist filtering, tile assembly and border envelope. */
class WrappedTest {

    @Test
    fun theChipShowsFromDecemberToMidJanuary() {
        assertTrue(WrappedSeason.inSeason(LocalDate.of(2026, 12, 1)))
        assertTrue(WrappedSeason.inSeason(LocalDate.of(2026, 12, 31)))
        assertTrue(WrappedSeason.inSeason(LocalDate.of(2027, 1, 15)))
        assertFalse(WrappedSeason.inSeason(LocalDate.of(2027, 1, 16)))
        assertFalse(WrappedSeason.inSeason(LocalDate.of(2026, 11, 30)))
    }

    @Test
    fun theYearIsThisYearFromTheTimeItsSummaryCanBeOut() {
        assertEquals(2026, WrappedSeason.year(LocalDate.of(2026, 12, 19)))
        assertEquals(2026, WrappedSeason.year(LocalDate.of(2027, 1, 5)))
        assertEquals(2026, WrappedSeason.year(LocalDate.of(2026, 11, 29)))
    }

    private fun playlist(id: String, name: String, owner: String = "spotify") =
        SpotifyPlaylist(
            id = id,
            name = name,
            images = listOf(SpotifyImage(url = "https://img/$id")),
            owner = SpotifyPlaylistOwner(id = owner, displayName = if (owner == "spotify") "Spotify" else owner),
        )

    @Test
    fun onlyTheServicesSummaryPlaylistsNamingTheYearAreKept() {
        val library = listOf(
            playlist("mine", "Your Top Songs 2026"),
            playlist("user", "my 2026 faves", owner = "someone"),
            playlist("old", "Your Top Songs 2025"),
            playlist("hits", "Hits 2026"),
        )
        val catalog = listOf(
            playlist("usa", "Top Tracks of 2026 USA"),
            playlist("global", "Top Tracks of 2026 Global"),
            playlist("club", "Barça Matchday: Top Tracks of 2026"),
            playlist("mine", "Your Top Songs 2026"),
            playlist("fan", "Wrapped 2026 fan list", owner = "fan"),
        )
        val picked = WrappedPlaylists.pick(2026, library, catalog)
        assertEquals(listOf("mine", "global", "usa"), picked.map { it.id })
        assertTrue(picked.first().yours)
        assertFalse(picked.last().yours)
        assertEquals("https://img/global", picked[1].image)
    }

    @Test
    fun shortcutGridPairsStoryReplayPersonalSongsAndBalancesOddCounts() {
        val playlists = listOf(
            WrappedPlaylist("mine", "Your Top Songs 2026", "https://img/mine", yours = true),
            WrappedPlaylist("global", "Top Tracks of 2026 Global", "https://img/global", yours = false),
            WrappedPlaylist("artists", "Top Artists of 2026 Global", "https://img/artists", yours = false),
            WrappedPlaylist("usa", "Top Tracks of 2026 USA", "https://img/usa", yours = false),
            WrappedPlaylist("uk", "Top Tracks of 2026 UK", "https://img/uk", yours = false),
            WrappedPlaylist("au", "Top Tracks of 2026 AU", "https://img/au", yours = false),
        )
        val topArtist = RankedEntry("Daft Punk", null, "https://img/artist", "artist-id", 600_000L, 12)

        val full = buildShortcutTiles(2026, playlists, topArtist)
        assertEquals(8, full.size)
        assertTrue(full[0] is WrappedShortcut.Story)
        assertTrue(full[1] is WrappedShortcut.Replay)
        assertEquals("mine", (full[2] as WrappedShortcut.Playlist).playlist.id)
        assertEquals("global", (full[3] as WrappedShortcut.Playlist).playlist.id)

        // Five playlists + Story + Replay = 7; the top artist fills slot 8 so no orphan row appears.
        val balanced = buildShortcutTiles(2026, playlists.take(5), topArtist)
        assertEquals(8, balanced.size)
        assertEquals("Daft Punk", (balanced.last() as WrappedShortcut.Artist).artist.title)
    }

    @Test
    fun madeForYouAlwaysLeadsWithReplayAndIncludesPersonalPlaylistAndStory() {
        val personal = WrappedPlaylist("mine", "Your Top Songs 2026", "https://img/mine", yours = true)
        val topAlbum = RankedEntry("Discovery", "Daft Punk", "https://img/album", "alb1", 900_000L, 18)
        val summary = ReplaySummary(
            period = ReplayPeriod.THIS_YEAR,
            label = "2026",
            totalMs = 1_240L * 60_000L,
            totalPlays = 320,
            songs = emptyList(),
            artists = emptyList(),
            albums = listOf(topAlbum),
            genres = emptyList(),
            hourOfDay = List(24) { 0L },
            busiestDay = null,
            busiestDayMs = 0L,
            distinctSongs = 110,
            distinctArtists = 40,
            distinctAlbums = 22,
            since = "2026-01",
        )
        val yearData = ReplayYearData(2026, summary, emptyMap(), emptyList(), null)
        val items = buildMadeForYouItems(2026, listOf(personal), yearData)
        assertEquals(4, items.size)
        assertTrue(items[0] is MadeForYouItem.ReplayHub)
        assertTrue(items[0].caption.contains("1,240") || items[0].caption.contains("1240"))
        assertEquals("mine", (items[1] as MadeForYouItem.TopSongs).playlist.id)
        assertTrue(items[2] is MadeForYouItem.YearStory)
        assertEquals("Discovery", (items[3] as MadeForYouItem.TopAlbum).album.title)
    }

    @Test
    fun borderSweepEnvelopeRampsSmoothlyAndSettlesToZero() {
        assertEquals(0f, borderSweepEnvelope(0f), 1e-4f)
        assertTrue(borderSweepEnvelope(0.07f) in 0.5f..0.85f)
        assertEquals(1f, borderSweepEnvelope(0.45f), 1e-4f)
        assertTrue(borderSweepEnvelope(0.90f) in 0.5f..0.85f)
        assertEquals(0f, borderSweepEnvelope(1f), 1e-4f)
    }

    @Test
    fun artistMetricShowsTheListeningTimeReplayRanksBy() {
        assertEquals("3h 15m", formatArtistMetric(plays = 40, ms = (3 * 60 + 15) * 60_000L))
        assertEquals("2h", formatArtistMetric(plays = 20, ms = 120 * 60_000L))
        // An artist ranked higher for listening longer never shows a smaller number than one
        // below it, as a play count could.
        assertEquals("42 min", formatArtistMetric(plays = 6, ms = 42 * 60_000L))
        assertEquals("31 min", formatArtistMetric(plays = 7, ms = 31 * 60_000L))
        assertEquals("Under a minute", formatArtistMetric(plays = 1, ms = 30_000L))
        assertEquals("3 plays", formatArtistMetric(plays = 3, ms = 0L))
        assertEquals("1 play", formatArtistMetric(plays = 1, ms = 0L))
    }
}

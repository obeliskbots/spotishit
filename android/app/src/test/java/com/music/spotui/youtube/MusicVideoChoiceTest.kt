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
package com.music.spotui.youtube

import android.app.Application
import com.metrolist.innertube.pages.SearchPage
import com.music.spotui.youtube.YouTubeTrackMatch.Candidate
import com.music.spotui.youtube.YouTubeTrackMatch.Kind
import com.music.spotui.youtube.YouTubeTrackMatch.Target
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The music video chosen for [EXPECTED], a list of songs that covers same titles by other artists,
 * covers, remixes, live and slowed versions, re-recordings, remasters, titles in other scripts and
 * songs without a video. The answers were recorded from YouTube Music on 2026-12-22: the plain
 * search, the one that names the official video, and the song search.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicVideoChoiceTest {
    @Test
    fun theRightVideoOrNoneIsChosen() {
        val songs = JSONArray(javaClass.getResource("/youtube/video-search.json")!!.readText())
        val chosen = (0 until songs.length()).map(songs::getJSONObject).associate { song ->
            val target = Target("x", song.getString("title"), song.getString("artist"), song.getLong("ms"))
            val uploads = candidates(song.getJSONArray("songs"), Kind.SONG)
            val upload = uploads.mapNotNull { found -> YouTubeTrackMatch.score(target, found, video = false)?.let { found to it } }
                .maxByOrNull { it.second }?.first ?: YouTubeTrackMatch.translated(target, uploads)
            val videos = candidates(song.getJSONArray("videos"), null) + candidates(song.getJSONArray("official"), null)
            "${target.title} | ${target.artist}" to YouTubeTrackMatch.pickVideo(target, videos, upload)?.videoId
        }
        assertEquals(EXPECTED.lines(), chosen.lines())
    }

    private fun Map<String, String?>.lines() = entries.joinToString("\n") { "${it.key}: ${it.value}" }

    /** Rows of [id, type, title, [[artist, channel]], seconds, views]. */
    private fun candidates(rows: JSONArray, kind: Kind?): List<Candidate> = (0 until rows.length()).map(rows::getJSONArray).map { row ->
        val artists = row.getJSONArray(3).let { list -> (0 until list.length()).map(list::getJSONArray) }
        Candidate(
            videoId = row.getString(0),
            title = row.getString(2),
            artists = artists.map { it.getString(0) },
            durationMs = row.getLong(4) * 1000,
            kind = kind ?: when (row.getString(1)) {
                "ATV" -> Kind.SONG
                "OMV" -> Kind.OFFICIAL_VIDEO
                else -> Kind.OTHER_VIDEO
            },
            artistIds = artists.map { it.getString(1) }.filter { it.isNotEmpty() },
            views = SearchPage.viewsOf(row.getString(5)),
        )
    }

    private companion object {
        val EXPECTED = linkedMapOf(
            "Never Gonna Give You Up | Rick Astley" to "dQw4w9WgXcQ",
            "Take On Me | a-ha" to "djV11Xbc914",
            "bad guy | Billie Eilish" to "DyDfgMOUjCI",
            "Blinding Lights | The Weeknd" to "4NRXx6U8ABQ",
            "Around the World | Daft Punk" to "K0HSD_i2DvA",
            "Bad Romance | Lady Gaga" to "qrO4YZeyl0I",
            "Hello | Adele" to "YQHsXMglC9A",
            "Hello | Lionel Richie" to "mHONNcZbwDY",
            "Despacito | Luis Fonsi, Daddy Yankee" to "kJQP7kiw5Fk",
            "Despacito - Remix | Luis Fonsi, Daddy Yankee, Justin Bieber" to null,
            "Hurt | Johnny Cash" to "8AHCfZTRGiI",
            "Hurt | Nine Inch Nails" to null,
            "All Along the Watchtower | Bob Dylan" to null,
            "Love Story (Taylor's Version) | Taylor Swift" to null,
            "Love Story | Taylor Swift" to "8xg3vE8Ie_E",
            "All Too Well (10 Minute Version) (Taylor's Version) (From The Vault) | Taylor Swift" to "sRxrwjOtIag",
            "Bohemian Rhapsody - Remastered 2011 | Queen" to "fJ9rUzIMcZQ",
            "Smells Like Teen Spirit | Nirvana" to "hTWKbfoikeg",
            "Creep | Radiohead" to "XFkzRNyygfk",
            "Creep - Acoustic | Radiohead" to null,
            "Gangnam Style | PSY" to "9bZkp7q19f0",
            "アイドル | YOASOBI" to "ZRtdQ81jPUQ",
            "Idol | YOASOBI" to null,
            "봄날 | BTS" to "xEeFrLSkMm8",
            "夜に駆ける | YOASOBI" to "x8VYWazR5mE",
            "Tum Hi Ho | Mithoon, Arijit Singh" to "-gCDXZRgE1k",
            "La Noyée | Yann Tiersen" to null,
            "Digital Love | Daft Punk" to "4whD6uAryMs",
            "Something About Us | Daft Punk" to "sOS9aOIXPEk",
            "Weightless | Marconi Union" to "UfcAVejslrU",
            "Shape of You | Ed Sheeran" to "JGwWNGJdvx8",
            "Shape of You - Acoustic | Ed Sheeran" to null,
            "Mr. Brightside | The Killers" to "gGdGFtwCNBE",
            "Someone Like You - Live from the Brits | Adele" to null,
            "Valerie (feat. Amy Winehouse) - Version Revisited | Mark Ronson, Amy Winehouse" to "bixuI_GV5I0",
            "STAY (with Justin Bieber) | The Kid LAROI, Justin Bieber" to "kTJczUoc26U",
            "Dance Monkey | Tones And I" to "q0hyYWKXF0Q",
            "Dreams - 2004 Remaster | Fleetwood Mac" to "Y3ywicffOj4",
            "Wonderwall - Remastered | Oasis" to "bx1Bh8ZvH84",
            "Heat Waves | Glass Animals" to "mRD0-GxqHVo",
            "Heat Waves - Slowed | Glass Animals" to null,
            "Easy On Me | Adele" to "U3ASj1L6_sY",
            "Limbo | Freddie Dredd" to "glkSGJU-yLw",
            "Resonance | HOME" to "8GW6sLrK40k",
            "Space Song | Beach House" to "jVG_Q5pyMaM",
            "Fade Into You | Mazzy Star" to "ImKY6TZEyrI",
            "Sweater Weather | The Neighbourhood" to "GCdwKhTtNNw",
            "Numb | Linkin Park" to "kXYiU_JCYtU",
            "Numb / Encore | JAY-Z, Linkin Park" to "_1oO4wzPCmE",
            "La Vie en rose | Édith Piaf" to "rzeLynj1GYM",
            "Nour El Ein | Amr Diab" to "KLJA-srM_yM",
            "Группа крови | Kino" to null,
            "Anti-Hero | Taylor Swift" to "b1kbLwvqugk",
            "Anti-Hero (feat. Bleachers) | Taylor Swift, Bleachers" to null,
            "Runaway | AURORA" to "d_HlPboLRL8",
            "Runaway | Kanye West, Pusha T" to "L7_jYl8A73g",
            "Ghost | Justin Bieber" to "Fp8msa5uYsc",
            "Titanium (feat. Sia) | David Guetta, Sia" to "JRfuAukYTKg",
        )
    }
}

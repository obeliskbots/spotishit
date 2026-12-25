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

package com.music.spotui.auto

import com.music.spotui.auto.CarVoice.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks how spoken requests ("play ... on Spotishit") are read and matched against names. */
class CarVoiceTest {

    @Test
    fun generalRequestsAskForAnyMusic() {
        assertEquals(CarVoice.Request("", Kind.ANY, false), CarVoice.parse("play music on Spotishit"))
        assertEquals(CarVoice.Request("", Kind.ANY, false), CarVoice.parse(""))
        assertEquals(CarVoice.Request("", Kind.ANY, true), CarVoice.parse("shuffle"))
        assertEquals(CarVoice.Request("", Kind.ANY, true), CarVoice.parse("play some music on shuffle"))
    }

    @Test
    fun likedSongsAndDownloadsAreRecognised() {
        assertEquals(Kind.LIKED, CarVoice.parse("play my liked songs").kind)
        val shuffled = CarVoice.parse("shuffle my favourite songs on Spotishit")
        assertEquals(Kind.LIKED, shuffled.kind)
        assertTrue(shuffled.shuffle)
        assertEquals(Kind.DOWNLOADS, CarVoice.parse("play my downloads").kind)
    }

    @Test
    fun playlistsAreFoundByEitherWordOrder() {
        assertEquals(CarVoice.Request("Road Trip", Kind.PLAYLIST, false), CarVoice.parse("play my Road Trip playlist"))
        assertEquals(CarVoice.Request("chill vibes", Kind.PLAYLIST, true), CarVoice.parse("shuffle playlist chill vibes"))
        assertEquals(CarVoice.Request("Gym", Kind.PLAYLIST, true), CarVoice.parse("play the Gym playlist on shuffle in Spotishit"))
    }

    @Test
    fun songsByAnArtistKeepTheWholePhraseToo() {
        val request = CarVoice.parse("play Stand by Me")
        assertEquals(Kind.SONG, request.kind)
        assertEquals("Stand", request.text)
        assertEquals("Me", request.artist)
        assertEquals("Stand by Me", request.spoken)
        val song = CarVoice.parse("play the song Creep by Radiohead")
        assertEquals(CarVoice.Request("Creep", Kind.SONG, false, "Radiohead", "Creep by Radiohead"), song)
    }

    @Test
    fun albumsArtistsAndPodcastsAreRecognised() {
        assertEquals(CarVoice.Request("OK Computer", Kind.ALBUM, false), CarVoice.parse("play the album OK Computer"))
        assertEquals(CarVoice.Request("Taylor Swift", Kind.ARTIST, false), CarVoice.parse("play songs by Taylor Swift"))
        assertEquals(CarVoice.Request("The Daily", Kind.PODCAST, false), CarVoice.parse("play the podcast The Daily"))
        assertEquals(CarVoice.Request("Up First", Kind.PODCAST, false), CarVoice.parse("play Up First podcast"))
    }

    @Test
    fun theAssistantsFieldsComeFirst() {
        val playlist = CarVoice.parse("play focus", focus = "vnd.android.cursor.item/playlist", playlist = "Deep Focus")
        assertEquals(CarVoice.Request("Deep Focus", Kind.PLAYLIST, false), playlist)
        val song = CarVoice.parse("play x", focus = "vnd.android.cursor.item/audio", title = "Yellow", artist = "Coldplay")
        assertEquals(CarVoice.Request("Yellow", Kind.SONG, false, "Coldplay"), song)
        // A focus without the matching field falls back to the words.
        assertEquals(CarVoice.Request("Abbey Road", Kind.ALBUM, false), CarVoice.parse("play Abbey Road", focus = "vnd.android.cursor.item/album"))
    }

    @Test
    fun plainNamesAreAnyKind() {
        assertEquals(CarVoice.Request("Daft Punk", Kind.ANY, false), CarVoice.parse("Play Daft Punk"))
    }

    @Test
    fun namesAreComparedWithoutCaseAccentsOrPunctuation() {
        assertEquals("road trip mix", CarVoice.normalize("My Road-Trip Mix!"))
        assertEquals("beyonce", CarVoice.normalize("Beyoncé"))
        assertEquals("rock and roll", CarVoice.normalize("Rock & Roll"))
        assertEquals(100, CarVoice.score("road trip mix", "My Road-Trip Mix!"))
    }

    @Test
    fun scoresRankCloserNamesHigher() {
        assertEquals(90, CarVoice.score("chill", "Chill Vibes"))
        assertEquals(80, CarVoice.score("summer", "Best of Summer 2024"))
        assertEquals(70, CarVoice.score("vibes chill", "Chill evening vibes"))
        assertEquals(25, CarVoice.score("night drive", "Night Shift"))
        assertEquals(0, CarVoice.score("", "anything"))
    }

    @Test
    fun bestPicksTheHighestScoreAboveTheMinimum() {
        val names = listOf("Workout", "Chill Vibes", "Chill")
        assertEquals(2, CarVoice.best("chill", names))
        assertEquals(-1, CarVoice.best("jazz", names))
        // "work" is not a word of "Workout".
        assertEquals(-1, CarVoice.best("work", names))
    }

    @Test
    fun theLongerWordsBeforeANameAreLeftOutWhole() {
        assertEquals(CarVoice.Request("running", Kind.PLAYLIST, false), CarVoice.parse("start playing my running playlist"))
        assertEquals(Kind.LIKED, CarVoice.parse("shuffle play liked songs").kind)
    }

    /** "Play Love Me Like You Do" started a playlist called "Love". */
    @Test
    fun aNameThatOnlyBeginsTheRequestIsNoCloseMatch() {
        assertEquals(-1, CarVoice.best("love me like you do", listOf("Love"), 90))
        assertEquals(0, CarVoice.best("running songs", listOf("Running"), 70))
    }
}

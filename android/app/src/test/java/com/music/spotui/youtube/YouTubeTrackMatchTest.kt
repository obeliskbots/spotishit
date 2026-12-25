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

import com.music.spotui.youtube.YouTubeTrackMatch.Candidate
import com.music.spotui.youtube.YouTubeTrackMatch.Kind
import com.music.spotui.youtube.YouTubeTrackMatch.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTrackMatchTest {
    private val blinding = Target("0VjIjW4GlUZAMYd2vXMi3b", "Blinding Lights", "The Weeknd", 200_040L)

    private fun song(title: String, artist: String = "The Weeknd", ms: Long = 200_000L) =
        Candidate("song", title, listOf(artist), ms, Kind.SONG)

    private fun video(title: String, ms: Long, kind: Kind = Kind.OFFICIAL_VIDEO, artist: String = "The Weeknd") =
        Candidate("video", title, listOf(artist), ms, kind)

    @Test
    fun theSongUploadOfTheSameRecordingMatches() {
        assertNotNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights"), video = false))
    }

    @Test
    fun aSongUploadOfAnotherLengthIsAnotherRecording() {
        assertNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights", ms = 210_000L), video = false))
    }

    @Test
    fun versionWordsMustAgree() {
        assertNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights (Remix)"), video = false))
        val sped = Target("x", "Heat Waves - Sped Up", "Glass Animals", 160_000L)
        assertNull(YouTubeTrackMatch.score(sped, song("Heat Waves", "Glass Animals", 160_000L), video = false))
        assertNotNull(YouTubeTrackMatch.score(sped, song("Heat Waves (Sped Up)", "Glass Animals", 160_000L), video = false))
    }

    @Test
    fun anotherArtistIsNeverAMatch() {
        assertNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights", artist = "Someone Else"), video = false))
    }

    @Test
    fun theOfficialVideoMatchesEvenWhenItRunsLonger() {
        val official = video("The Weeknd - Blinding Lights (Official Video)", 262_000L)
        val lyrics = video("The Weeknd - Blinding Lights (Lyrics)", 201_000L, Kind.OTHER_VIDEO)
        assertEquals(official, YouTubeTrackMatch.pickVideo(blinding, listOf(lyrics.copy(videoId = "lyrics"), official), null))
    }

    @Test
    fun reactionsAndSongUploadsAreNotVideos() {
        assertNull(YouTubeTrackMatch.videoScore(blinding, video("Reaction to Blinding Lights", 300_000L, Kind.OTHER_VIDEO), null))
        assertNull(YouTubeTrackMatch.videoScore(blinding, song("Blinding Lights"), null))
        assertNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights"), video = true))
        assertNull(YouTubeTrackMatch.score(blinding, video("Blinding Lights", 200_000L), video = false))
    }

    @Test
    fun onlyAnOfficialVideoMayBeAShortFilmOrAnEdit() {
        fun score(ms: Long, kind: Kind) = YouTubeTrackMatch.videoScore(blinding, video("Blinding Lights", ms, kind), null)
        assertNotNull(score(200_040L + 400_000L, Kind.OFFICIAL_VIDEO))
        assertNull(score(200_040L + 400_000L, Kind.OTHER_VIDEO))
        assertNotNull(score(120_000L, Kind.OFFICIAL_VIDEO))
        assertNull(score(120_000L, Kind.OTHER_VIDEO))
        assertNull(score(200_040L + 900_000L, Kind.OFFICIAL_VIDEO))
        assertNull(score(40_000L, Kind.OFFICIAL_VIDEO))
    }

    @Test
    fun aVideoIsTheArtistsOwn() {
        val upload = song("Blinding Lights").copy(artistIds = listOf("UCweeknd"))
        fun score(artist: String, channel: String) =
            YouTubeTrackMatch.videoScore(blinding, video("Blinding Lights", 262_000L, artist = artist).copy(artistIds = listOf(channel)), upload)
        assertNotNull(score("The Weeknd", "UCweeknd"))
        assertNotNull("the same channel under another name", score("Abel", "UCweeknd"))
        assertNull("another channel with the same name", score("The Weeknd", "UCfan"))
        assertNull(YouTubeTrackMatch.videoScore(blinding, video("The Weeknd - Blinding Lights", 200_000L, artist = "Some Channel"), null))
    }

    @Test
    fun theVideoEverybodyKnowsIsPreferred() {
        val known = video("Blinding Lights (Official Video)", 262_000L).copy(videoId = "known", views = 1_000_000_000)
        val other = video("Blinding Lights", 203_000L).copy(videoId = "other", views = 14_000_000)
        assertEquals(known, YouTubeTrackMatch.pickVideo(blinding, listOf(other, known), null))
    }

    @Test
    fun aVideoKeepsTheVersionTheTrackNames() {
        fun score(title: String, found: String, artist: String = "Taylor Swift") =
            YouTubeTrackMatch.videoScore(Target("x", title, artist, 235_000L), video(found, 237_000L, artist = "Taylor Swift"), null)
        assertNull(score("Love Story (Taylor's Version)", "Love Story"))
        assertNotNull(score("Love Story (Taylor's Version)", "Love Story (Taylor’s Version) [Official Lyric Video]"))
        assertNull(score("Love Story", "Love Story (Taylor’s Version) [Official Lyric Video]"))
        assertNotNull(score("All Too Well (10 Minute Version) (Taylor's Version)", "All Too Well (10 Minute Version)"))
        assertNull(score("Anti-Hero (feat. Bleachers)", "Anti-Hero (Official Music Video)", "Taylor Swift, Bleachers"))
    }

    @Test
    fun aPictureOfTheCoverIsNoVideo() {
        assertNull(YouTubeTrackMatch.videoScore(blinding, video("Blinding Lights (Official Audio)", 200_000L), null))
        assertNull(YouTubeTrackMatch.videoScore(blinding, video("Blinding Lights (Behind The Scenes)", 200_000L), null))
        assertNotNull(YouTubeTrackMatch.videoScore(blinding, video("Blinding Lights (Extended Video Version)", 300_000L), null))
    }

    @Test
    fun featuresAreRemovedButWithInATitleStays() {
        assertEquals("Dancing with Myself", YouTubeTrackMatch.withoutFeatures("Dancing with Myself"))
        assertEquals("Song", YouTubeTrackMatch.withoutFeatures("Song (feat. Other)"))
        assertEquals("Song", YouTubeTrackMatch.withoutFeatures("Song [with Other]"))
        assertEquals("Song", YouTubeTrackMatch.withoutFeatures("Song feat. Other"))
    }

    @Test
    fun uploadDecorationsAreCleaned() {
        assertEquals("Blinding Lights", YouTubeTrackMatch.cleanTitle("Blinding Lights (Official Video) | 4K"))
        assertEquals("Blinding Lights", YouTubeTrackMatch.cleanTitle("Blinding Lights [Official Music Video]"))
    }

    @Test
    fun theLeadArtistIsTheFirstName() {
        assertEquals("Glass Animals", YouTubeTrackMatch.leadArtist("Glass Animals, iann dior"))
        assertEquals("Calvin Harris", YouTubeTrackMatch.leadArtist("Calvin Harris feat. Rihanna"))
        assertEquals("Blinding Lights The Weeknd", YouTubeTrackMatch.searchText(blinding))
    }

    @Test
    fun spedUpWrittenAsOneWordCounts() {
        val sped = Target("x", "Heat Waves - Sped Up", "Glass Animals", 160_000L)
        assertNotNull(YouTubeTrackMatch.score(sped, song("Heat Waves (spedup)", "Glass Animals", 160_000L), video = false))
    }

    @Test
    fun othersMayUploadTheRecordingButNotTheirOwnVersion() {
        fun others(title: String, ms: Long) =
            YouTubeTrackMatch.score(blinding, video(title, ms, Kind.OTHER_VIDEO, artist = "Some Channel"), video = true)
        assertNotNull(others("The Weeknd - Blinding Lights", 201_000L))
        assertNotNull(others("The Weeknd - Blinding Lights (Lyrics)", 202_000L))
        assertNull("another length", others("The Weeknd - Blinding Lights", 230_000L))
        assertNull(others("The Weeknd - Blinding Lights (кавер)", 200_000L))
        assertNull(others("The Weeknd - Blinding Lights (Male Ver.)", 200_000L))
        assertNull(others("The Weeknd - Blinding Lights | Drum Sheet Music", 200_000L))
        assertNull(YouTubeTrackMatch.score(blinding, song("Blinding Lights (The Weeknd)", artist = "Hits Selection"), video = false))
    }

    @Test
    fun anArtistAndTitleMayBeSpelledDifferently() {
        val republic = Target("x", "Joumhoureyet Alby", "Mohamad Eskandar", 231_000L)
        assertNotNull(YouTubeTrackMatch.score(republic, song("Joumhoureyet Alby", "Mohamad Iskandar", 232_000L), video = false))
        assertNotNull(YouTubeTrackMatch.score(republic, song("Joumhouriyet Albe", "Mohamad Iskandar", 232_000L), video = false))
        assertNull("another length", YouTubeTrackMatch.score(republic, song("Joumhouriyet Albe", "Mohamad Iskandar", 234_000L), video = false))
    }

    @Test
    fun anEqualTitleAndLengthDoNotReplaceTheArtist() {
        val rain = Target("x", "Jupiter Mazha", "Dhanwin K B, Apoorva Sandhya", 221_500L)
        assertNull(YouTubeTrackMatch.score(rain, song("Jupiter Mazha", "MC SZE", 221_000L), video = false))
    }

    @Test
    fun theSingerDecidesBetweenVersionsOfAFilmSong() {
        fun match(target: Target, title: String, vararg artists: String) =
            YouTubeTrackMatch.score(target, Candidate("song", title, artists.toList(), target.durationMs, Kind.SONG), video = false)
        val one = Target("x", "The One", "Sid Sriram, Santhosh Narayanan, SVDP, Vivek", 239_000L)
        assertNotNull(match(one, "The One", "Sid Sriram", "Santhosh Narayanan", "Svdp"))
        assertNull(match(one, "The One", "Sarthak Kalyani", "The Indian Choral Ensemble", "Svdp"))
        // The composer is credited first by one service and not at all by the other.
        assertNotNull(match(Target("x", "Kesariya", "Pritam, Arijit Singh, Amitabh Bhattacharya", 268_000L), "Kesariya", "Arijit Singh"))
        val dheema = Target("x", "Dheema", "Anirudh Ravichander, Sri Sai Kiran", 235_000L)
        val telugu = match(dheema, "Dheema (From \"Love Insurance Kompany (Telugu)\")", "Anirudh Ravichander", "Sri Sai Kiran")!!
        assertTrue(telugu > match(dheema, "Dheema (From \"Love Insurance Kompany\")", "Anirudh Ravichander")!!)
    }

    @Test
    fun aNamedVersionIsAnotherRecording() {
        val cupid = Target("x", "Cupid", "FIFTY FIFTY", 174_000L)
        assertNull(YouTubeTrackMatch.score(cupid, song("Cupid (Twin Ver.) (feat. Sabrina Carpenter)", "FIFTY FIFTY", 174_000L), video = false))
        assertNotNull(YouTubeTrackMatch.score(cupid, song("Cupid", "FIFTY FIFTY", 175_000L), video = false))
    }
}

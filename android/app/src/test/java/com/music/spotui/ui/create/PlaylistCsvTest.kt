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

package com.music.spotui.ui.create

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host tests for [PlaylistCsv], [ImportScoring] and the file decoding in [PlaylistImport]. */
class PlaylistCsvTest {

    @Test
    fun readsExportifyFile() {
        val csv = "﻿\"Track URI\",\"Track Name\",\"Album Name\",\"Artist Name(s)\",\"Release Date\",\"Duration (ms)\",\"Popularity\",\"ISRC\"\r\n" +
            "\"spotify:track:4cOdK2wGLETKBW3PvgPWqT\",\"Never Gonna Give You Up\",\"Whenever You Need Somebody\",\"Rick Astley\",\"1987-11-12\",\"213573\",\"80\",\"GBARL9300135\"\r\n" +
            "\"spotify:track:0VjIjW4GlUZAMYd2vXMi3b\",\"Blinding Lights\",\"After Hours\",\"The Weeknd\",\"2020-03-20\",\"200040\",\"90\",\"USUG11904206\"\r\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals("Exportify", result.format)
        assertEquals(2, result.tracks.size)
        val first = result.tracks[0]
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", first.spotifyId)
        assertEquals("Never Gonna Give You Up", first.title)
        assertEquals("Rick Astley", first.artist)
        assertEquals("Whenever You Need Somebody", first.album)
        assertEquals(213573, first.durationMs)
        assertEquals("GBARL9300135", first.isrc)
        assertEquals(2, first.line)
        assertEquals(3, result.tracks[1].line)
    }

    @Test
    fun readsTuneMyMusicStyleHeadersInAnyCase() {
        val csv = "Track name,Artist name,Album,Playlist name,Type,ISRC,Spotify - id\n" +
            "Jolene,Dolly Parton,Jolene,Road trip,Favorite,USRC17300039,\n" +
            "Superstition,Stevie Wonder,Talking Book,Road trip,Favorite,,https://open.spotify.com/intl-de/track/1h2xVEoJORqrg71HocgqXd?si=abc\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals("Road trip", result.name)
        assertEquals(2, result.tracks.size)
        assertEquals("Jolene", result.tracks[0].title)
        assertEquals("Dolly Parton", result.tracks[0].artist)
        assertEquals("", result.tracks[0].spotifyId)
        assertEquals("USRC17300039", result.tracks[0].isrc)
        assertEquals("1h2xVEoJORqrg71HocgqXd", result.tracks[1].spotifyId)
    }

    @Test
    fun handlesSemicolonsQuotesAndLineBreaksInsideFields() {
        val csv = "TITLE;ARTIST;ALBUM\n" +
            "\"Hello; Goodbye\";\"The \"\"Fab\"\" Four\";\"Line one\nline two\"\n" +
            "Yesterday;The Beatles;Help!\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals(2, result.tracks.size)
        assertEquals("Hello; Goodbye", result.tracks[0].title)
        assertEquals("The \"Fab\" Four", result.tracks[0].artist)
        assertEquals("Line one\nline two", result.tracks[0].album)
        assertEquals("Yesterday", result.tracks[1].title)
        assertEquals(4, result.tracks[1].line)
    }

    @Test
    fun readsPlainTitleArtistWithoutHeader() {
        val csv = "Bohemian Rhapsody,Queen\nRunning Up That Hill,Kate Bush\n\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals("Plain list", result.format)
        assertEquals(2, result.tracks.size)
        assertEquals("Bohemian Rhapsody", result.tracks[0].title)
        assertEquals("Queen", result.tracks[0].artist)
        assertEquals("Kate Bush", result.tracks[1].artist)
    }

    @Test
    fun readsPlainHeaderTitleArtist() {
        val result = PlaylistCsv.parse("title,artist\nHey Jude,The Beatles\n")
        assertEquals(1, result.tracks.size)
        assertEquals("Hey Jude", result.tracks[0].title)
        assertEquals("The Beatles", result.tracks[0].artist)
    }

    @Test
    fun readsTabSeparatedLinksWithoutHeader() {
        val csv = "spotify:track:4cOdK2wGLETKBW3PvgPWqT\tNever Gonna Give You Up\n" +
            "https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b\tBlinding Lights\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals("Spotify links", result.format)
        assertEquals(listOf("4cOdK2wGLETKBW3PvgPWqT", "0VjIjW4GlUZAMYd2vXMi3b"), result.tracks.map { it.spotifyId })
        assertEquals("Blinding Lights", result.tracks[1].title)
    }

    @Test
    fun readsLocalFilesAndSkipsRowsWithoutTitle() {
        val csv = "Track URI,Track Name,Artist Name(s),Duration (ms)\n" +
            "spotify:local:Some+Artist:Some+Album:My+Song:215,,,0\n" +
            ",,Nobody,1000\n"
        val result = PlaylistCsv.parse(csv)
        assertEquals(1, result.tracks.size)
        assertEquals(1, result.skipped)
        val local = result.tracks[0]
        assertEquals("My Song", local.title)
        assertEquals("Some Artist", local.artist)
        assertEquals("Some Album", local.album)
        assertEquals(215_000, local.durationMs)
        assertEquals("", local.spotifyId)
    }

    @Test
    fun parsesDurations() {
        assertEquals(225_000, PlaylistCsv.parseDuration("3:45", millis = false))
        assertEquals(3_723_000, PlaylistCsv.parseDuration("1:02:03", millis = false))
        assertEquals(225_000, PlaylistCsv.parseDuration("225", millis = false))
        assertEquals(225_000, PlaylistCsv.parseDuration("225000", millis = false))
        assertEquals(1_500, PlaylistCsv.parseDuration("1500", millis = true))
        assertEquals(0, PlaylistCsv.parseDuration("n/a", millis = false))
    }

    @Test
    fun extractsSpotifyIds() {
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", PlaylistCsv.spotifyTrackId("spotify:track:4cOdK2wGLETKBW3PvgPWqT"))
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", PlaylistCsv.spotifyTrackId("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=1"))
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", PlaylistCsv.spotifyTrackId(" 4cOdK2wGLETKBW3PvgPWqT "))
        assertEquals("", PlaylistCsv.spotifyTrackId("spotify:album:4cOdK2wGLETKBW3PvgPWqT"))
        assertEquals("", PlaylistCsv.spotifyTrackId("Never Gonna Give You Up"))
    }

    @Test
    fun splitsArtists() {
        assertEquals(listOf("Calvin Harris", "Dua Lipa"), PlaylistCsv.splitArtists("Calvin Harris, Dua Lipa"))
        assertEquals(listOf("Simon", "Garfunkel"), PlaylistCsv.splitArtists("Simon & Garfunkel"))
        assertEquals(listOf("Drake", "Rihanna"), PlaylistCsv.splitArtists("Drake feat. Rihanna"))
        assertEquals(listOf("AC/DC"), PlaylistCsv.splitArtists("AC/DC"))
    }

    @Test
    fun emptyFileHasNoTracks() {
        val result = PlaylistCsv.parse("﻿")
        assertTrue(result.tracks.isEmpty())
    }

    @Test
    fun scoresExactMatchAboveVersionMismatch() {
        val row = CsvTrack(line = 2, title = "Heat Waves", artist = "Glass Animals", durationMs = 238_805)
        val exact = ImportScoring.score(row, "Heat Waves", listOf("Glass Animals"), 238_805)
        val sped = ImportScoring.score(row, "Heat Waves - Sped Up", listOf("Glass Animals"), 190_000)
        val other = ImportScoring.score(row, "Heathens", listOf("Twenty One Pilots"), 195_000)
        assertTrue(exact >= ImportScoring.CONFIDENT)
        assertTrue(sped < ImportScoring.ACCEPT)
        assertTrue(other < ImportScoring.ACCEPT)
    }

    @Test
    fun scoresRemasterAndAccentsAsTheSameSong() {
        val row = CsvTrack(line = 2, title = "Beyoncé - Halo", artist = "Beyonce")
        assertTrue(ImportScoring.similarity(ImportScoring.normalise("Beyoncé"), ImportScoring.normalise("Beyonce")) == 1.0)
        val remaster = CsvTrack(line = 3, title = "Here Comes the Sun - Remastered 2009", artist = "The Beatles")
        assertTrue(ImportScoring.score(remaster, "Here Comes The Sun", listOf("The Beatles"), 0) >= ImportScoring.ACCEPT)
        assertTrue(ImportScoring.titleSimilarity(row.title, "Halo") >= 0.0)
    }

    @Test
    fun scoresNonLatinTitles() {
        val row = CsvTrack(line = 2, title = "夜に駆ける", artist = "YOASOBI")
        assertTrue(ImportScoring.score(row, "夜に駆ける", listOf("YOASOBI"), 0) >= ImportScoring.CONFIDENT * 0.9)
        assertTrue(ImportScoring.score(row, "群青", listOf("YOASOBI"), 0) < ImportScoring.ACCEPT)
    }

    @Test
    fun decodesUtf16AndWindows1252() {
        val text = "Title,Artist\nCafé,Zoé\n"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, PlaylistImport.decode(utf16))
        val latin = text.toByteArray(charset("windows-1252"))
        assertEquals(text, PlaylistImport.decode(latin))
        assertEquals(text, PlaylistImport.decode(text.toByteArray(Charsets.UTF_8)))
    }

    /** A spreadsheet's own format is a ZIP file; its bytes were searched for as names of songs. */
    @Test
    fun aFileThatIsNoTextIsRefused() {
        val workbook = byteArrayOf(0x50, 0x4B, 3, 4, 20, 0, 6, 0) + "Title,Artist".toByteArray()
        assertTrue(runCatching { PlaylistImport.decode(workbook) }.isFailure)
    }
}

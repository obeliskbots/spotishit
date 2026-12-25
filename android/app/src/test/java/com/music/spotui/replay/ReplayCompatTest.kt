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
package com.music.spotui.replay

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.compat.artworkAt
import com.music.spotui.replay.compat.durationMillis
import com.music.spotui.replay.compat.durationText
import com.music.spotui.replay.compat.isSong
import com.music.spotui.replay.compat.toReplaySong
import com.music.spotui.replay.ui.year.BestPart
import com.music.spotui.replay.ui.year.BestParts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the code that connects the Replay pages to Spotishit's player and lyrics. */
class ReplayCompatTest {

    @Test
    fun artworkSizeCodeFollowsTheRequestedSize() {
        val url = "https://i.scdn.co/image/ab67616d0000b273abcdef0123456789abcdef01"
        assertEquals(url.replace("b273", "4851"), url.artworkAt(48))
        assertEquals(url.replace("b273", "1e02"), url.artworkAt(160))
        assertEquals(url, url.artworkAt(480))
        val other = "https://example.org/cover.jpg"
        assertEquals(other, other.artworkAt(160))
        assertNull((null as String?).artworkAt(160))
    }

    @Test
    fun durationTextRoundTrips() {
        assertEquals("3:05", durationText(185_000))
        assertNull(durationText(0))
        assertEquals(185_000L, "3:05".durationMillis())
        assertEquals(3_725_000L, "1:02:05".durationMillis())
        assertEquals(0L, "soon".durationMillis())
        assertEquals(0L, (null as String?).durationMillis())
    }

    @Test
    fun queueEntryKeepsTheSpotifyIdAsItsKey() {
        val song = SongsModel(
            id = 7,
            title = "Song",
            album = "Album",
            singer = "Artist",
            coverUri = "https://i.scdn.co/image/x",
            url = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b",
            durationMs = 200_000,
        ).toReplaySong()
        assertNotNull(song)
        assertEquals("0VjIjW4GlUZAMYd2vXMi3b", song!!.videoId)
        assertEquals("Album", song.albumName)
        assertEquals("3:20", song.durationText)
        assertEquals(200_000L, song.durationMs)
        assertNull(song.localUri)
    }

    @Test
    fun explicitSpotifyIdWinsOverTheUrl() {
        val song = SongsModel(
            id = 1,
            title = "Song",
            album = "",
            singer = "Artist",
            coverUri = "",
            url = "https://cdn.example/stream",
            spotifyTrackId = "4uLU6hMCjMI75M1A2tKUQC",
        ).toReplaySong()
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", song?.videoId)
    }

    @Test
    fun localFileKeepsItsUri() {
        val uri = "content://media/external/audio/media/42"
        val song = SongsModel(id = 2, title = "Home recording", album = "", singer = "Me", coverUri = "", url = uri).toReplaySong()
        assertEquals(uri, song?.videoId)
        assertEquals(uri, song?.localUri)
    }

    @Test
    fun liveRadioStationIsSkipped() {
        val station = SongsModel(4, "Club FM", "Live radio", "Germany", "", "radio:com.example.radio/1234")
        assertNull(station.toReplaySong())
    }

    @Test
    fun aPodcastEpisodeIsNoSong() {
        val episode = SongsModel(5, "Episode 12", "A show", "Its host", "", "episode:0VjIjW4GlUZAMYd2vXMi3b")
        assertNull(episode.toReplaySong())
        assertFalse(episode.isSong())
        assertTrue(episode.copy(url = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b").isSong())
    }

    @Test
    fun loadingEntryIsSkipped() {
        assertNull(SongsModel(3, "", "", "", "", "spotify:track:0VjIjW4GlUZAMYd2vXMi3b").toReplaySong())
    }

    @Test
    fun replayTrackFromAFileCanBeQueuedAgain() {
        val uri = "file:///sdcard/Music/song.mp3"
        val model = Song(videoId = uri, title = "Song", artist = "Artist", thumbnailUrl = null, localUri = uri)
            .toSongsModel()
        assertEquals(uri, model?.url)
        assertEquals("Song", model?.title)
        assertNull(Song(videoId = "unknown-key", title = "Lost", artist = "A", thumbnailUrl = null).toSongsModel())
    }

    @Test
    fun aSongOfAnExtensionCanBeQueuedAgain() {
        for (address in listOf("server:com.example.engine/album/7", "https://music.youtube.com/watch?v=abc")) {
            val played = SongsModel(5, "Song", "Album", "Artist", "", address).toReplaySong()
            assertEquals(address, played?.toSongsModel()?.url)
        }
    }

    @Test
    fun syncedLyricsBecomeTimedLines() {
        val data = JSONObject()
            .put("mode", "Line")
            .put(
                "lines",
                JSONArray()
                    .put(JSONObject().put("text", "First").put("start", 1_000))
                    .put(JSONObject().put("text", "").put("start", 4_000))
                    .put(JSONObject().put("text", "Second").put("start", 6_000)),
            )
        val lines = BestParts.linesOf(data)
        assertEquals(3, lines?.size)
        assertEquals(1_000L, lines!![0].timeMs)
        assertEquals(true, lines[1].isGap)
        assertEquals("Second", lines[2].text)
    }

    @Test
    fun unsyncedLyricsGiveNoLines() {
        assertNull(BestParts.linesOf(JSONObject().put("mode", "Static").put("lines", JSONArray())))
        assertNull(BestParts.linesOf(null))
    }

    @Test
    fun repeatedChorusIsPickedFromLyrics() {
        val chorus = listOf("We go up", "and we never come down")
        var t = 0L
        val lines = buildList {
            fun add(text: String) {
                add(com.music.spotui.replay.compat.LyricLine(t, text)); t += 4_000
            }
            add("Opening verse line one"); add("Opening verse line two")
            chorus.forEach(::add)
            add("Second verse line one"); add("Second verse line two")
            chorus.forEach(::add)
            add("Bridge"); chorus.forEach(::add)
        }
        val start = BestPart.pick(null, lines, durationMs = t + 20_000)
        assertEquals(com.music.spotui.replay.ui.year.BestPartStart.Source.LYRICS, start.source)
        // The clip opens a quarter second before the first chorus line.
        assertEquals(7_750L, start.startMs)
    }
}

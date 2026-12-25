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

package com.music.spotui.podcast

import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyImage
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the podcast helpers that do not need a device: format labels and queue entries. */
class PodcastsTest {

    @Test
    fun formatLabelNamesCodecAndBitrate() {
        assertEquals("MP3 · 128 kbps", Podcasts.formatLabel("MP3_128"))
        assertEquals("MP4 · 96 kbps", Podcasts.formatLabel("mp4_96"))
        assertEquals("OGG", Podcasts.formatLabel("OGG"))
        assertEquals("", Podcasts.formatLabel(""))
    }

    @Test
    fun episodeQueueEntryUsesStableIdAndShowFallbacks() {
        val episode = SpotifyEpisodeDetails(
            id = "abc123",
            name = "Episode one",
            durationMs = 3_600_000L,
            images = emptyList(),
            showImages = listOf(SpotifyImage(url = "https://example.invalid/show.jpg", width = 640, height = 640)),
        )
        val song = Podcasts.songOf(episode, fallbackShow = "The Show")
        assertEquals("episode:abc123", song.url)
        assertEquals("episode:abc123".hashCode() and 0x7fffffff, song.id)
        assertEquals("The Show", song.singer)
        assertEquals("The Show", song.album)
        assertEquals("https://example.invalid/show.jpg", song.coverUri)
        assertEquals(3_600_000, song.durationMs)
    }

    /** The parts of an episode's page ask for the same entry at the same moment. */
    @Test
    fun theDetailsOfAnEpisodeAreAskedForOnce() = runBlocking {
        val before = Podcasts.detailsSource
        val asked = CopyOnWriteArrayList<String>()
        var answers = true
        Podcasts.detailsSource = { id ->
            asked += id
            delay(50)
            if (answers) Result.success(SpotifyEpisodeDetails(id = id, name = "Episode")) else Result.failure(IOException("no connection"))
        }
        try {
            List(3) { async { Podcasts.details("shared") } }.awaitAll().forEach { assertEquals("shared", it.getOrThrow().id) }
            Podcasts.details("shared")
            Podcasts.details("other")
            assertEquals(listOf("shared", "other"), asked)
            answers = false
            assertTrue(Podcasts.details("lost").isFailure)
            answers = true
            assertTrue("a failure is not kept", Podcasts.details("lost").isSuccess)
        } finally {
            Podcasts.detailsSource = before
        }
    }
}

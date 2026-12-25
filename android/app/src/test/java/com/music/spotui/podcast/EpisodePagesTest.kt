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

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks which queue entries have an episode page and what the page knows of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodePagesTest {
    private val episode = SongsModel(7, "Part 1: Start & end?", "The Show", "The Show", "https://example.invalid/c.jpg", "episode:0123456789abcdefABCDEF", durationMs = 60_000)

    @Test
    fun anEpisodeHasAPageAndASongHasNone() {
        assertEquals("episode/0123456789abcdefABCDEF?name=Part%201%3A%20Start%20%26%20end%3F", EpisodePages.route(episode))
        assertNull(EpisodePages.route(episode.copy(url = "spotify:track:0123456789abcdefABCDEF")))
    }

    @Test
    fun thePageShowsWhatTheQueueKnows() {
        EpisodePages.route(episode)
        val known = EpisodePages.known("0123456789abcdefABCDEF")!!
        assertEquals("Part 1: Start & end?", known.episode.title)
        assertEquals("The Show", known.episode.showName)
        assertEquals(60_000L, known.episode.durationMs)
        assertEquals(listOf(episode), known.queue)
    }

    @Test
    fun linksNameTheEpisode() {
        assertEquals("https://open.spotify.com/episode/abc", EpisodePages.link("abc"))
    }
}

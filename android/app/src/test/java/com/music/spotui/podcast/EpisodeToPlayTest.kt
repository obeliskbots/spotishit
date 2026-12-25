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

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.screens.episodeToPlay
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks which episode the play button of a show starts. */
class EpisodeToPlayTest {
    private fun episode(id: String, playable: Boolean = true) =
        EpisodeInfo(id, id, "", 60_000L, "", "", "show", "Show", false, playable, SongsModel(0, id, "", "", "", id))

    private val started = PodcastProgress.Entry(20_000L, 60_000L, played = false, updatedAt = 1L)
    private val played = PodcastProgress.Entry(0L, 60_000L, played = true, updatedAt = 1L)

    @Test
    fun theEpisodeInProgressComesFirst() {
        val list = listOf(episode("new"), episode("old"))
        assertEquals(1, episodeToPlay(list, mapOf("old" to started)))
    }

    @Test
    fun anEpisodeThatCannotBePlayedIsPassedOver() {
        val list = listOf(episode("closed", playable = false), episode("heard"), episode("open"))
        assertEquals(2, episodeToPlay(list, mapOf("closed" to started, "heard" to played)))
    }

    @Test
    fun aShowHeardToItsEndStartsWithItsNewestEpisode() {
        val list = listOf(episode("closed", playable = false), episode("newest"), episode("older"))
        assertEquals(1, episodeToPlay(list, mapOf("newest" to played, "older" to played)))
        assertEquals(0, episodeToPlay(list.take(1), emptyMap()))
    }
}

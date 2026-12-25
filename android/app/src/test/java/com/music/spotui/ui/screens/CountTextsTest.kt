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

package com.music.spotui.ui.screens

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.ui.create.builtFrom
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks that a count of one is not written like several. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CountTextsTest {
    @Test
    fun oneIsNotSeveral() {
        assertEquals(listOf("1 song", "2 songs"), listOf(1, 2).map(::songCount))
        assertEquals(listOf("1 play", "2 plays"), listOf(1, 2).map(SpotifyCatchup::plays))
        assertEquals(listOf("1 play logged", "2 plays logged"), listOf(1, 2).map(::playsLogged))
    }

    @Test
    fun aSingleSongOrPlayIsNotATaste() {
        assertEquals("It gets more personal as you listen.", builtFrom(likedSongs = 1, plays = 1))
        assertEquals("Built from your 40 plays.", builtFrom(likedSongs = 1, plays = 40))
        assertEquals("Built from your 12 liked songs.", builtFrom(likedSongs = 12, plays = 0))
        assertEquals("Built from your 12 liked songs and 40 plays.", builtFrom(likedSongs = 12, plays = 40))
    }

    @Test
    fun anEpisodeOfAnotherYearSaysWhichOne() {
        fun meta(date: String) = episodeMeta(
            FacetItem.Episode("e", "Folge", "Show", "", 48 * 60_000L, date, true, SongsModel(1, "Folge", "Show", "Show", "", "episode:e")),
        )
        assertEquals("Dec 9, 2020 · 48 min", meta("2020-12-09T05:00:00Z"))
        assertEquals("Jun 9 · 48 min", meta("${java.time.LocalDate.now().year}-06-09T05:00:00Z"))
    }
}

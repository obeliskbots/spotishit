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

package com.music.spotui.play

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks that the shuffle tracker keeps the selected position of a song that appears more than
 * once in a restored queue, instead of moving to its first copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalShuffleIndexTest {

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Shuffle test $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:shuffle$id",
        durationMs = 180_000,
    )

    /** A player state whose selected row is [index]. */
    private fun selected(index: Int) = CurrentSongState().apply { selectIndex(index) }

    @Test
    fun secondCopyOfASongStaysSelected() {
        val a = song(1)
        val list: List<SongsModel> = listOf(a, song(2), a, song(3))
        assertEquals(2, LocalShuffle.indexFor(selected(2), list, 1))
    }

    @Test
    fun indexThatNamesAnotherSongFallsBackToTheFirstCopy() {
        val a = song(1)
        val list: List<SongsModel> = listOf(song(2), a, song(3), a)
        assertEquals(1, LocalShuffle.indexFor(selected(0), list, 1))
        assertEquals(1, LocalShuffle.indexFor(selected(9), list, 1))
    }
}

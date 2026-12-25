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

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows glide only when a song joined or left the list, never because the page is scrolled. */
class RowGlideTest {
    private fun keysOf(vararg ids: String, arrangement: String = "") =
        songRowKeys(ids.map { SongsModel(7, "Title", "Album", "Artist", "", "query:$it", it) }, arrangement)

    private val keys = keysOf("a", "b", "c")

    @Test
    fun onlyAChangeOfTheSongsMakesRowsGlide() {
        val glide = RowGlide(keys)
        glide.note(keys)
        glide.note(keysOf("a", "b", "c"))
        assertFalse("the same songs, drawn again while the header changes its height", glide.on)
        glide.note(keysOf("a", "b", "c", "d"))
        assertFalse("the next page of a long list", glide.on)
        glide.note(keysOf("a", "c", "d"))
        assertTrue("a song was removed", glide.on)
        glide.end()
        glide.note(keysOf("x", "a", "c", "d"))
        assertTrue("a song was added at the top", glide.on)
        glide.end()
        glide.note(keysOf("x", "a", "c", "d", arrangement = "title"))
        assertTrue("the list was sorted", glide.on)
    }

    @Test
    fun everyRowHasAKeyOfItsOwn() {
        assertEquals(listOf("title:a:1", "title:b:1", "title:a:2", "title:7:1", "title:a:3"), keysOf("a", "b", "a", "", "a", arrangement = "title").toList())
    }
}

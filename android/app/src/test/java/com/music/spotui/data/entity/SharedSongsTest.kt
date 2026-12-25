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

package com.music.spotui.data.entity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A list that was read again keeps the songs that are already in memory. */
class SharedSongsTest {

    private fun songs(ids: IntRange) = ids.map { SongsModel(it, "Title $it", "Album", "Artist", "", "query:$it", "id$it", durationMs = it) }

    @Test
    fun anUnchangedListIsTheOneAlreadyHeld() {
        val held = songs(0..50)
        assertSame(held, songs(0..50).sharedWith(held))
        val read = songs(0..50)
        assertSame(read, read.sharedWith(null))
    }

    @Test
    fun onlyNewAndChangedSongsAreNewObjects() {
        val held = songs(0..50)
        val read = songs(60..61) + songs(1..50).map { if (it.id == 7) it.copy(title = "Renamed") else it }
        val shared = read.sharedWith(held)
        assertEquals(read, shared)
        assertSame(read[0], shared[0])
        assertSame(held[1], shared[2])
        assertEquals("Renamed", shared[8].title)
        assertSame(held[50], shared.last())
    }
}

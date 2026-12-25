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
package com.music.spotui.additions

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** How the listener's additions join the rows of a playlist. */
class AdditionRowsTest {
    private fun row(id: String, title: String = id, plays: Boolean? = null) =
        SongsModel(id.hashCode(), title, "", if (title.isEmpty()) "" else "Artist", "", "spotify:track:$id", spotifyTrackId = id, spotifyPlayable = plays)

    private fun engine(address: String) = SongsModel(address.hashCode(), address, "", "Artist", "", address)

    private fun names(rows: List<SongsModel>) = rows.map { it.additionKey }

    @Test
    fun `a playlist without additions stays the same list`() {
        val rows = listOf(row("a"), row("b"))
        assertSame(rows, AdditionRows.join(rows, emptyList(), whole = true))
    }

    @Test
    fun `additions follow at the end once every row is listed`() {
        val rows = listOf(row("a"), row("b"))
        val additions = listOf(Addition(row("c")), Addition(engine("server:x/1")))
        assertEquals(listOf("a", "b", "c", "server:x/1"), names(AdditionRows.join(rows, additions, whole = true)))
        assertSame(rows, AdditionRows.join(rows, additions, whole = false))
    }

    @Test
    fun `a song the playlist holds itself gives no second row`() {
        val rows = listOf(row("a"), row("b"))
        assertSame(rows, AdditionRows.join(rows, listOf(Addition(row("a"))), whole = true))
    }

    @Test
    fun `a song the playlist holds itself is not one of the listener's`() {
        val added = listOf(Addition(row("a")), Addition(engine("server:x/1")))
        assertEquals(setOf("server:x/1"), AdditionRows.keysOutside(listOf(row("a"), row("b")), added))
        assertEquals(emptySet<String>(), AdditionRows.keysOutside(listOf(row("a")), emptyList()))
    }

    @Test
    fun `only songs that add a row are counted`() {
        val added = listOf(Addition(row("a")), Addition(engine("server:x/1"), replaces = "b"), Addition(engine("server:x/2")))
        assertEquals(1, AdditionRows.extra(listOf(row("a"), row("b", title = "")), added))
        assertEquals(2, AdditionRows.extra(null, added))
    }

    @Test
    fun `a song takes the place of the removed row, also in a list that still loads`() {
        val stand = listOf(Addition(engine("server:x/1"), replaces = "b"))
        val hidden = listOf(row("a"), row("b", title = ""), row("c"))
        val greyed = listOf(row("a"), row("b", plays = false), row("c"))
        for (rows in listOf(hidden, greyed)) {
            assertEquals(listOf("a", "server:x/1", "c"), names(AdditionRows.join(rows, stand, whole = false)))
        }
    }

    @Test
    fun `it gives way when the row plays again and goes to the end when the row is gone for good`() {
        val stand = listOf(Addition(engine("server:x/1"), replaces = "b"))
        val back = listOf(row("a"), row("b"), row("c"))
        assertSame(back, AdditionRows.join(back, stand, whole = true))
        assertEquals(listOf("a", "c", "server:x/1"), names(AdditionRows.join(listOf(row("a"), row("c")), stand, whole = true)))
    }

    @Test
    fun `a removed song listed twice is replaced once`() {
        val rows = listOf(row("b", title = ""), row("a"), row("b", title = ""))
        val joined = AdditionRows.join(rows, listOf(Addition(row("c"), replaces = "b")), whole = true)
        assertEquals(listOf("c", "a", "b"), names(joined))
    }

    @Test
    fun `the same song is kept once and a later pick replaces the earlier one`() {
        val first = AdditionRows.with(emptyList(), listOf(Addition(row("a")), Addition(row("a")), Addition(row("c"), "gone")))
        assertEquals(listOf("a", "c"), first.map { it.key })
        val second = AdditionRows.with(first, listOf(Addition(row("d"), "gone")))
        assertEquals(listOf("a", "d"), second.map { it.key })
        val moved = AdditionRows.with(second, listOf(Addition(row("a"), "gone")))
        assertEquals(listOf(Addition(row("a"), "gone")), moved)
    }
}

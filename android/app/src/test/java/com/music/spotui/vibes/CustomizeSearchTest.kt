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

package com.music.spotui.vibes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks the search of the Customize editor and the colour codes it accepts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CustomizeSearchTest {
    private fun first(query: String) = CustomizeSearch.find(query).firstOrNull()?.let { it.part to it.title }

    @Test
    fun commonWordsFindTheirPlace() {
        assertEquals(Part.FONT, first("font")?.first)
        assertEquals(Part.COLOURS, first("hex")?.first)
        assertEquals(Part.DECOR, first("flowers")?.first)
        assertTrue(CustomizeSearch.find("wisteria").any { it.part == Part.DECOR })
        assertTrue(CustomizeSearch.find("snow").any { it.part == Part.DECOR })
        assertEquals(Part.LIBRARY_LAYOUT, first("columns")?.first)
        assertEquals(Part.MINI, first("song colour")?.first)
        assertEquals(Part.LAYOUT, first("pinned playlists")?.first)
        assertEquals(Part.SEEK, first("winamp")?.first)
        assertTrue(CustomizeSearch.find("vinyl").any { it.part == Part.COVER })
        assertTrue(CustomizeSearch.find("sakura").any { it.part == Part.DESIGNS })
        assertTrue(CustomizeSearch.find("zzzz").isEmpty())
    }

    @Test
    fun anEmptySearchListsTheParts() {
        val listed = CustomizeSearch.find("  ")
        assertEquals(Part.entries.toSet(), listed.map { it.part }.toSet())
        assertTrue(listed.all { it.heading == null })
    }

    @Test
    fun translatedNamesAreFound() {
        val words = mapOf("Font" to "Schrift", "Seek bar" to "Suchleiste")
        assertEquals(Part.FONT, CustomizeSearch.find("schri") { words[it] ?: it }.first().part)
    }

    @Test
    fun colourCodes() {
        assertEquals(0xFF000000.toInt(), ColourMatch.parse("#000000"))
        assertEquals(0xFF1DB954.toInt(), ColourMatch.parse("1db954"))
        assertEquals(0xFFAABBCC.toInt(), ColourMatch.parse("#abc"))
        assertNull(ColourMatch.parse("#12"))
        assertNull(ColourMatch.parse("blue"))
        assertEquals("1DB954", ColourMatch.hex(0xFF1DB954.toInt()))
    }

    @Test
    fun coloursAroundAnyColourStayReadable() {
        for (seed in listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF1DB954.toInt(), 0xFFFF0000.toInt(), 0xFF101418.toInt(), 0xFFFFF176.toInt())) {
            val p = ColourMatch.around(seed)
            val text = androidx.core.graphics.ColorUtils.calculateContrast(p[ColourMatch.TEXT], p[ColourMatch.BACKGROUND])
            val accent = androidx.core.graphics.ColorUtils.calculateContrast(p[ColourMatch.ACCENT], p[ColourMatch.BACKGROUND])
            assertTrue("Text on %06X: %.1f".format(seed and 0xFFFFFF, text), text >= 6.9)
            assertTrue("Accent on %06X: %.1f".format(seed and 0xFFFFFF, accent), accent >= 2.9)
        }
        assertNotNull(ColourMatch.parse(ColourMatch.hex(ColourMatch.around(0xFF336699.toInt())[0])))
    }

    @Test
    fun aBlackBackgroundStaysBlack() {
        val p = ColourMatch.background(ColourMatch.around(0xFF1DB954.toInt()), 0xFF000000.toInt())
        assertEquals(0xFF000000.toInt(), p[ColourMatch.BACKGROUND])
    }
}

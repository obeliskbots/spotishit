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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor's dots show where a tap opens each part. */
class PartDotsTest {
    private val parts = EditorPage.PLAYING.parts

    @Test
    fun aDotSitsInTheMiddleOfItsPart() {
        val regions = mapOf(Part.COVER to Rect(100f, 300f, 900f, 1_100f), Part.BACKDROP to Rect(0f, 0f, 1_000f, 2_000f))
        assertEquals(Offset(500f, 700f), dotAt(Part.COVER, parts, regions, 80f))
        assertNull(dotAt(Part.SEEK, parts, regions, 80f))
    }

    @Test
    fun theBackgroundsDotIsWhereATapOpensTheBackground() {
        val regions = mapOf(
            Part.BACKDROP to Rect(0f, 0f, 1_000f, 2_000f), Part.COVER to Rect(50f, 250f, 950f, 1_150f),
            Part.TITLE to Rect(50f, 1_200f, 700f, 1_320f), Part.SEEK to Rect(50f, 1_360f, 950f, 1_460f), Part.BUTTONS to Rect(50f, 1_500f, 950f, 1_700f),
        )
        val dot = dotAt(Part.BACKDROP, parts, regions, 80f)!!
        assertEquals(Part.BACKDROP, partAt(parts, regions, dot))
    }

    /** The Library's background is covered by its list everywhere, so its dot lies on the list, away from the other dots. */
    @Test
    fun aCoveredBackgroundKeepsADotOfItsOwn() {
        val library = EditorPage.LIBRARY.parts
        val regions = mapOf(
            Part.LIBRARY_BACKDROP to Rect(0f, 0f, 1_000f, 2_000f), Part.LIBRARY_TOP to Rect(0f, 0f, 1_000f, 400f),
            Part.LIBRARY_LAYOUT to Rect(0f, 400f, 1_000f, 2_000f), Part.LIBRARY_COVERS to Rect(40f, 600f, 160f, 720f),
        )
        val dot = dotAt(Part.LIBRARY_BACKDROP, library, regions, 180f)!!
        val others = library.filter { it != Part.LIBRARY_BACKDROP }.mapNotNull { dotAt(it, library, regions, 180f) }
        assertTrue(others.size == 3 && others.all { (it - dot).getDistance() >= 180f })
    }

    /** What hangs along the top opens "Effects" on every page, not the background behind it. */
    @Test
    fun theTopOfEveryPageOpensTheEffects() {
        val strip = Rect(0f, 0f, 1_080f, 240f)
        val home = mapOf(
            Part.DECOR to strip, Part.LAYOUT to Rect(0f, 0f, 1_080f, 2_400f), Part.BACKGROUND to Rect(0f, 0f, 1_080f, 394f),
            Part.CHIPS to Rect(150f, 130f, 1_080f, 235f), Part.TABS to Rect(0f, 2_200f, 1_080f, 2_400f),
        )
        val library = mapOf(
            Part.DECOR to strip, Part.LIBRARY_BACKDROP to Rect(0f, 0f, 1_080f, 2_400f), Part.LIBRARY_TOP to Rect(0f, 118f, 1_080f, 400f),
            Part.LIBRARY_LAYOUT to Rect(0f, 400f, 1_080f, 2_400f), Part.LIBRARY_COVERS to Rect(40f, 600f, 200f, 760f),
        )
        val playing = mapOf(Part.DECOR to strip, Part.BACKDROP to Rect(0f, 0f, 1_080f, 2_400f), Part.COVER to Rect(60f, 380f, 1_020f, 1_340f))
        mapOf(EditorPage.HOME to home, EditorPage.LIBRARY to library, EditorPage.PLAYING to playing).forEach { (page, regions) ->
            assertEquals(Part.DECOR, partAt(page.placed, regions, Offset(540f, 60f)))
            val dots = page.placed.mapNotNull { part -> dotAt(part, page.placed, regions, 180f)?.let { part to it } }.toMap()
            assertEquals(regions.keys, dots.keys)
            assertEquals(Part.DECOR, partAt(page.placed, regions, dots.getValue(Part.DECOR)))
            dots.forEach { (part, dot) -> assertTrue("$page $part", dots.all { (other, at) -> other == part || (at - dot).getDistance() >= 180f }) }
        }
        // The chips lie in front of the strip and keep their own taps.
        assertEquals(Part.CHIPS, partAt(EditorPage.HOME.placed, home, Offset(600f, 180f)))
    }
}

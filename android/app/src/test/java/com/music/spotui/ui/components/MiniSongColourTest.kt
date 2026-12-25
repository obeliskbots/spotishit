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

package com.music.spotui.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.music.spotui.dj.DjUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The song's colour on the Now Playing bar and page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniSongColourTest {
    private val covers = listOf(
        0xFFFFFFFF, 0xFFFFF27A, 0xFFC87028, 0xFFE02020, 0xFF3FD16B, 0xFF4FA8FF, 0xFFB9A5FF, 0xFF101014, 0xFF000000,
    ).map { Color(it) }

    @Test
    fun whiteTextIsReadableOnTheColourOfEveryCover() {
        for (cover in covers) {
            val card = songCard(cover, Color(0xFF121212))
            val contrast = 1.05f / (card.luminance() + 0.05f)
            assertTrue("$cover gives $contrast", contrast >= 4.4f)
        }
    }

    @Test
    fun aDarkCoverKeepsItsColour() {
        val red = Color(0xFF7A1010)
        assertEquals(red, songCard(red, Color(0xFF121212)))
    }

    @Test
    fun aDarkAccentIsReadableOnNowPlaying() {
        for (argb in listOf(0xFF846300, 0xFF2F6B45, 0xFFB82E60, 0xFF1A1A1D, 0xFF0000FF, 0xFF000000)) {
            val shown = accentOnDark(Color(argb))
            assertTrue(Integer.toHexString(shown.toArgb()), shown.luminance() >= 0.29f)
        }
        val violet = Color(0xFFC6A5FF)
        assertEquals(violet, accentOnDark(violet))
    }

    @Test
    fun theColourSurvivesTheDjTint() {
        val orange = Color(0xFFC87028)
        assertEquals(orange.toArgb(), Color(DjUi.tint(orange.value.toLong()).toULong()).toArgb())
        assertEquals(orange.toArgb(), Color(DjUi.miniTint(orange.value.toLong()).toULong()).toArgb())
    }

    /**
     * The Java helpers take and return a colour as its packed value. `Color(Long)` reads its
     * argument as 0xAARRGGBB instead, which turns every packed colour into transparent black, so
     * a packed value has to be passed as a ULong.
     */
    @Test
    fun packedColoursAreNeverReadAsArgb() {
        val call = Regex("""Color\((?:[A-Za-z.]+\.)?(?:LookUi|DjUi|ThemeStore)\.[a-zA-Z]+\(.*value\.toLong\(\)\)*\)""")
        val wrong = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (call.containsMatchIn(line) && "toULong()" !in line) "${file.name}:${i + 1}: ${line.trim()}" else null
            }
        }.toList()
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}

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

package com.music.spotui.ui.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetLyricsTest {
    private val lines = listOf(
        WidgetLyrics.Line(1_000, 3_000, "first"),
        WidgetLyrics.Line(3_200, 5_000, "second"),
        WidgetLyrics.Line(20_000, 22_000, "after the break"),
    )

    private fun lineAt(lines: List<WidgetLyrics.Line>, positionMs: Long): String? =
        WidgetLyrics.frame(lines, positionMs)?.takeIf { !it.pause }?.text

    @Test
    fun nothingBeforeTheFirstLine() {
        assertNull(lineAt(lines, 0))
    }

    @Test
    fun linesAppearSlightlyBeforeTheyAreSung() {
        assertEquals("first", lineAt(lines, 900))
        assertEquals("first", lineAt(lines, 2_700))
        assertEquals("second", lineAt(lines, 3_100))
    }

    @Test
    fun longPausesClearTheLine() {
        assertEquals("second", lineAt(lines, 5_100))
        assertNull(lineAt(lines, 9_000))
        assertEquals("after the break", lineAt(lines, 19_900))
        assertNull(lineAt(lines, 30_000))
    }

    private val worded = WidgetLyrics.Line(
        10_000,
        12_000,
        "one two three",
        listOf(
            WidgetLyrics.Word(0, 3, 10_000, 10_400),
            WidgetLyrics.Word(4, 7, 10_600, 11_000),
            WidgetLyrics.Word(8, 13, 11_200, 12_000),
        ),
    )

    @Test
    fun wordsLightUpAsTheyAreSungAndTheWaitEndsAtTheNextWord() {
        val first = WidgetLyrics.frame(listOf(worded), 10_000)!!
        assertEquals(3, first.sung)
        assertEquals(500L, first.waitMs)
        val second = WidgetLyrics.frame(listOf(worded), 10_500)!!
        assertEquals(7, second.sung)
        assertEquals(first.key, second.key)
    }

    @Test
    fun introAndLongPausesShowTheDots() {
        assertTrue(WidgetLyrics.frame(lines, 0)!!.pause)
        assertTrue(WidgetLyrics.frame(lines, 9_000)!!.pause)
        assertEquals(WidgetLyrics.END, WidgetLyrics.frame(lines, 30_000)!!.key)
    }

    @Test
    fun longLinesAreSplitIntoPartsThatFitAndFollowTheWords() {
        val parts = WidgetLyrics.split(worded) { it.length <= 8 }
        assertEquals(listOf("one two", "three"), parts.map { worded.text.substring(it.from, it.to) })
        assertEquals(11_200L, parts[1].start)
        val frame = WidgetLyrics.frame(listOf(worded), 11_100) { _, line -> WidgetLyrics.split(line) { it.length <= 8 } }!!
        assertEquals("three", frame.text)
        assertEquals(5, frame.sung)
    }

    @Test
    fun partsWithoutWordTimesFollowTheirShareOfTheLine() {
        val line = WidgetLyrics.Line(0, 1_000, "aaaa bbbb")
        val parts = WidgetLyrics.split(line) { it.length <= 4 }
        assertEquals(2, parts.size)
        assertEquals(555L, parts[1].start)
    }
}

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

package com.music.spotui.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset
import java.util.Locale

/** Lyrics files beside the listener's own music, as different programs write them. */
class LyricsTextTest {
    private fun bytes(vararg mark: Int, text: String, charset: Charset): ByteArray =
        ByteArray(mark.size) { mark[it].toByte() } + text.toByteArray(charset)

    @Test
    fun aFileIsReadInItsOwnEncoding() {
        val text = "[00:01.00]Für Élise"
        assertEquals(text, LyricsText.decode(text.toByteArray()))
        assertEquals(text, LyricsText.decode(bytes(0xEF, 0xBB, 0xBF, text = text, charset = Charsets.UTF_8)))
        assertEquals(text, LyricsText.decode(bytes(0xFF, 0xFE, text = text, charset = Charsets.UTF_16LE)))
        assertEquals(text, LyricsText.decode(bytes(0xFE, 0xFF, text = text, charset = Charsets.UTF_16BE)))
        assertEquals(text, LyricsText.decode(text.toByteArray(charset("windows-1252")), Locale.GERMANY))
        val chinese = "[00:01.00]月亮代表我的心"
        assertEquals(chinese, LyricsText.decode(chinese.toByteArray(charset("GB18030")), Locale.SIMPLIFIED_CHINESE))
    }

    @Test
    fun theOffsetMovesEveryLine() {
        val lrc = "[ti:Song]\n[offset:+500]\n[00:00.20]One\n[00:02.00]Two\n[bg:<00:02.50>(Oh)]"
        assertEquals(500, LyricsText.offsetMs(lrc))
        assertEquals(-250, LyricsText.offsetMs("[offset: -250]\n[00:01.00]One"))
        assertEquals(0, LyricsText.offsetMs("[00:01.00]One"))
        val lines = TtmlLyrics.parseLrc(lrc, "Test", 500).getJSONArray("lines")
        assertEquals(listOf(0L, 1_500L), List(lines.length()) { lines.getJSONObject(it).getLong("start") })
        assertEquals(2_000L, lines.getJSONObject(1).getJSONArray("background").getJSONObject(0).getLong("start"))
    }

    @Test
    fun aSongOutsideTheCatalogueHasATimingOfItsOwn() {
        assertEquals("spotify:track:abc", LyricsTrackOffsets.song("spotify:track:abc", "Song", "Artist"))
        assertEquals("song|artist", LyricsTrackOffsets.song("", "Song", "Artist"))
        assertEquals("", LyricsTrackOffsets.song("", "", "Artist"))
    }
}

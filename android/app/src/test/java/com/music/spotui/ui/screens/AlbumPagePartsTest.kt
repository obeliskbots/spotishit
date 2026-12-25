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
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests the release line of the album page and the Select mode the list pages share. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumPagePartsTest {
    private val today = LocalDate.of(2026, 12, 21)

    private fun meta(type: String, date: String, precision: String, locale: Locale = Locale.US) =
        albumMetaText(type, date, precision, locale, today)

    @Test
    fun theDateIsAsExactAsTheCatalogStatesIt() {
        assertEquals("EP • Nov 24, 2023", meta("ep", "2023-11-24T00:00:00Z", "day"))
        assertEquals("Album • Nov 2023", meta("album", "2023-11-01T00:00:00Z", "month"))
        assertEquals("Album • 1975", meta("album", "1975-01-01T00:00:00Z", "year"))
        assertEquals("Single • 1975", meta("single", "1975", ""))
    }

    @Test
    fun aReleaseOfThisYearLeavesTheYearOut() {
        assertEquals("EP • Apr 18", meta("ep", "2026-04-18T00:00:00Z", "day"))
        assertEquals("EP • Apr 2026", meta("ep", "2026-04-01T00:00:00Z", "month"))
    }

    @Test
    fun anUnknownDateLeavesTheKindAlone() {
        assertEquals("Album", meta("", "", ""))
    }

    private fun song(id: Int, track: String = "track$id") =
        SongsModel(id = id, title = "Song $id", album = "", singer = "", coverUri = "", url = "", spotifyTrackId = track)

    @Test
    fun chosenSongsKeepTheOrderOfTheList() {
        val songs = listOf(song(1), song(2), song(3, track = ""))
        val selection = SongSelection()
        assertNull(selection.mark(songs[0]))
        selection.switch()
        assertEquals(false, selection.mark(songs[0]))
        assertFalse(selection.hasSongs)
        selection.toggle(songs[2])
        selection.toggle(songs[0])
        assertTrue(selection.hasSongs)
        assertEquals(listOf(songs[0], songs[2]), selection.chosen(songs))
        selection.toggle(songs[0])
        assertEquals(listOf(songs[2]), selection.chosen(songs))
        selection.switch()
        assertNull(selection.mark(songs[2]))
        assertEquals(emptyList<SongsModel>(), selection.chosen(songs))
    }
}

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

import android.app.Application
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests the release year, written-out date and small print shown on the album page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumDetailsTest {
    @Test
    fun yearComesFromEveryStoredDateForm() {
        assertEquals("2019", AlbumDetails.yearOf("2019-03-29T00:00:00Z"))
        assertEquals("2019", AlbumDetails.yearOf("2019-03-29"))
        assertEquals("1975", AlbumDetails.yearOf("1975"))
        assertEquals("", AlbumDetails.yearOf(""))
        assertEquals("", AlbumDetails.yearOf("0000-00-00"))
        assertEquals("", AlbumDetails.yearOf("soon"))
    }

    @Test
    fun dateIsWrittenAsExactlyAsTheCatalogKnowsIt() {
        val us = Locale.US
        assertEquals("March 29, 2019", AlbumDetails.longDate("2019-03-29T00:00:00Z", "day", us))
        assertEquals("March 29, 2019", AlbumDetails.longDate("2019-03-29", "", us))
        assertEquals("March 2019", AlbumDetails.longDate("2019-03-01T00:00:00Z", "month", us))
        assertEquals("2019年3月", AlbumDetails.longDate("2019-03-01T00:00:00Z", "month", Locale.JAPAN))
        assertEquals("1975", AlbumDetails.longDate("1975-01-01T00:00:00Z", "year", us))
        assertEquals("1975", AlbumDetails.longDate("1975", "", us))
        assertEquals("", AlbumDetails.longDate("", "day", us))
    }

    @Test
    fun kindLabelsFollowTheReleaseType() {
        assertEquals("Album", AlbumDetails.kindLabel("album"))
        assertEquals("Single", AlbumDetails.kindLabel("SINGLE"))
        assertEquals("EP", AlbumDetails.kindLabel("ep"))
        assertEquals("Compilation", AlbumDetails.kindLabel("compilation"))
        assertEquals("Album", AlbumDetails.kindLabel(""))
    }

    @Test
    fun copyrightLinesGetTheirSignOnce() {
        assertEquals("© 2019 Darkroom", AlbumDetails.copyrightLine("2019 Darkroom", "C"))
        assertEquals("℗ 2019 Darkroom", AlbumDetails.copyrightLine(" 2019 Darkroom ", "P"))
        assertEquals("© 2019 Darkroom", AlbumDetails.copyrightLine("© 2019 Darkroom", "C"))
        assertEquals("(P) 2019 Darkroom", AlbumDetails.copyrightLine("(P) 2019 Darkroom", "P"))
        assertEquals("2019 Darkroom", AlbumDetails.copyrightLine("2019 Darkroom", null))
        assertNull(AlbumDetails.copyrightLine("  ", "C"))
    }

    @Test
    fun labelIsShownOnlyWhenNoCopyrightLineNamesIt() {
        val named = AlbumDetails(label = "Interscope", copyrights = listOf("© 2019 Interscope Records"))
        assertEquals(listOf("© 2019 Interscope Records"), named.creditLines())
        val unnamed = AlbumDetails(label = "Darkroom", copyrights = listOf("℗ 2019 Universal"))
        assertEquals(listOf("Darkroom", "℗ 2019 Universal"), unnamed.creditLines())
        assertEquals(emptyList<String>(), AlbumDetails().creditLines())
    }
}

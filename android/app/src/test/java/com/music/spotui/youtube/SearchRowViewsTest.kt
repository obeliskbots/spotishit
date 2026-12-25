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
package com.music.spotui.youtube

import com.metrolist.innertube.pages.SearchPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The view count in the second line of a search row. */
class SearchRowViewsTest {
    @Test
    fun theCountIsReadFromItsShortForm() {
        assertEquals(1_800_000_000L, SearchPage.viewsOf("1.8B views"))
        assertEquals(257_000_000L, SearchPage.viewsOf("257M views"))
        assertEquals(3_400L, SearchPage.viewsOf("3.4K views"))
        assertEquals(1_204L, SearchPage.viewsOf("1,204 views"))
        assertEquals(1L, SearchPage.viewsOf("1 view"))
    }

    @Test
    fun otherTextsHaveNone() {
        for (text in listOf(null, "", "Rick Astley", "3:33", "No views", "Views from the 6")) assertNull(text, SearchPage.viewsOf(text))
    }
}

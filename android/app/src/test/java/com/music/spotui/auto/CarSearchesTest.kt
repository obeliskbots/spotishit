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

package com.music.spotui.auto

import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CarSearchesTest {
    private val searches = CarSearches()
    private val items = listOf(MediaItem.EMPTY)

    @Test
    fun theFirstPageTakesWhatWasFoundAndTheOthersFollow() {
        searches.found("car", "abba", items)
        assertNull(searches.page("car", "queen", 0))
        assertEquals(items, searches.page("car", "abba", 0))
        assertEquals(items, searches.page("car", "abba", 1))
    }

    /** An answer without a connection stayed for the same words until the car asked for others. */
    @Test
    fun theSameWordsAreSearchedAgain() {
        searches.shown("car", "abba", emptyList())
        assertNull(searches.page("car", "abba", 0))
        searches.shown("car", "abba", items)
        assertEquals(items, searches.page("car", "abba", 1))
        assertNull(searches.page("car", "abba", 0))
    }
}

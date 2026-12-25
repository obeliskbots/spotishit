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

package com.music.spotui.data.preferences

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.AlbumsModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Albums among the recent searches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecentAlbumTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun album(id: String, name: String = "Greatest Hits") = AlbumsModel(1, "Queen", "", name, "1981", spotifyId = id)

    @Test
    fun albumsWithTheSameNameKeepTheirIds() {
        addRecentItem(context, recentAlbum(album("first")))
        addRecentItem(context, recentAlbum(album("second")))
        assertEquals(listOf("second", "first"), getRecentItems(context).map { it.catalogId })
    }

    @Test
    fun anAlbumThatWasNotedByItsNameIsNotListedTwice() {
        val noted = recentAlbum(album(""))
        assertEquals("", noted.catalogId)
        addRecentItem(context, noted)
        addRecentItem(context, recentAlbum(album("first")))
        assertEquals(listOf("first"), getRecentItems(context).map { it.catalogId })
    }
}

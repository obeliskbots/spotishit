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

package com.music.spotui.library

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Playlists that were deleted with their folder are hidden, but not after they are added again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeletedWithFolderTest {

    private fun hide(ids: Set<String>) {
        LibraryFolders::class.java.getDeclaredMethod("setLeaving", Set::class.java)
            .apply { isAccessible = true }.invoke(LibraryFolders, ids)
    }

    @After
    fun tearDown() = hide(emptySet())

    @Test
    fun aPlaylistAddedAgainIsListed() {
        hide(setOf("two", "three"))
        LibraryFolders.playlistAdded("two")
        assertEquals(setOf("three"), LibraryFolders.leaving)
    }
}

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
package com.music.spotui.ui.drive

import com.music.spotui.data.api.LibraryShortcuts
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.drive.DriveStore
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.isPinnedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Google Drive entry of Your Library. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DriveLibraryTest {
    private val playlist = LibraryEntry(spotifyId = "37i9dQZF1DXcBWIGoYBM5M", name = "Hits", subtitle = "Playlist • Spotify", coverUri = "", isPlaylist = true)

    @Test
    fun onlyAConnectedPhoneShowsIt() {
        assertNull(driveEntry(DriveStore.State(connected = false, songs = 12)))
        assertEquals("No songs yet", driveEntry(DriveStore.State(connected = true))!!.subtitle)
        assertEquals("12 songs", driveEntry(DriveStore.State(connected = true, songs = 12))!!.subtitle)
    }

    @Test
    fun itFollowsTheOtherShortcutsAndIsPinned() {
        val saved = LibraryShortcuts.entries() + playlist
        val entry = driveEntry(DriveStore.State(connected = true, songs = 1))
        val shown = withDrive(saved, entry)
        assertEquals(listOf("Liked Songs", "Downloaded", "Cached", "Google Drive", "Hits"), shown.map { it.name })
        assertTrue(isPinnedItem(LibraryUiItem.Entry(shown[3])))
        assertEquals(saved, withDrive(saved, null))
        // A library that is still being read stays empty.
        assertTrue(withDrive(emptyList(), entry).isEmpty())
    }
}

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
import android.os.Looper
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.queue.QueueTools
import com.music.spotui.ui.screens.LibraryFilter
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.LocalEntry
import com.music.spotui.ui.screens.buildLibraryUiItems
import com.music.spotui.ui.screens.filterLocalEntries
import com.music.spotui.ui.screens.matches
import com.music.spotui.ui.screens.offered
import com.music.spotui.update.AppNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The find fields of the lists take a text as it is typed: without accents, and with the space a keyboard adds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FindFieldsTest {
    private val song = SongsModel(1, "Déjà Vu", "B'Day", "Beyoncé", "", "file:///deja.flac", "")

    @Test
    fun theQueueFindsAnArtistWithoutTheAccent() {
        assertTrue(QueueTools.matches(song, "beyonce deja"))
        assertFalse(QueueTools.matches(song, "beyonce halo"))
    }

    @Test
    fun theSongsOnThePhoneAreFoundWithoutAccents() {
        val entries = listOf(LocalEntry(song, "a", "flac", 0, 0L, 0L, null))
        assertEquals(entries, filterLocalEntries(entries, "deja vu"))
        assertTrue(filterLocalEntries(entries, "halo").isEmpty())
    }

    @Test
    fun theLibraryAndItsShowsAreFoundWithoutAccents() {
        val entries = listOf(LibraryEntry("p", "Été 2026", "Playlist • Ana", "", isPlaylist = true, artists = ""))
        val found = buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "ete", LibrarySortOrder.RECENTS)
        assertEquals(listOf("Été 2026"), found.map { it.title })
        assertTrue(ShowInfo("s", "Café con Ana", "Señal", "", "", followed = true).matches("senal"))
    }

    @Test
    fun theSaveSheetFindsAPlaylistWithoutAccents() {
        val choices = listOf(PlaylistPicker.Choice("p", "Été 2026", "", 1))
        assertEquals(1, offered(choices, emptySet(), "ete", FolderTree.build(emptyList()), null).size)
    }

    /** A selection that holds only songs without a catalog id was added to nothing without a word. */
    @Test
    fun songsThatNoPlaylistTakesAreNotDroppedInSilence() {
        val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
        waiting.clear()
        try {
            PlaylistPicker.apply(
                RuntimeEnvironment.getApplication(), emptyList(), listOf(PlaylistPicker.Choice("p", "Mix", "", 1)), emptyList(),
                like = null, shown = emptyMap(),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Couldn't add to playlist"), waiting.map { it.text })
        } finally {
            waiting.clear()
        }
    }
}

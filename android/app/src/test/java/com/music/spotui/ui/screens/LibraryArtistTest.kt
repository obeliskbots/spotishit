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
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.music.spotui.data.api.libraryEntry
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.ui.navigation.artistRoute
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Go to artist" on an album of Your Library opens the album's first artist. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryArtistTest {
    private fun album(vararg artists: SpotifySimpleArtist) = SpotifyAlbum(id = "album", name = "Igor", artists = artists.asList())

    @Test
    fun aNameWithACommaStaysWhole() {
        val entry = album(SpotifySimpleArtist("tyler", "Tyler, The Creator"), SpotifySimpleArtist("other", "Other")).libraryEntry()
        assertEquals("Tyler, The Creator, Other", entry.artists)
        assertEquals(artistRoute("Tyler, The Creator", "tyler"), entry.firstArtistRoute())
    }

    @Test
    fun anEntryStoredEarlierNamesTheFirstOfItsList() {
        val entry = LibraryEntry("album", "First album", "Album • Mira, Ada", "", false, "Mira, Ada")
        assertEquals(artistRoute("Mira", ""), entry.firstArtistRoute())
    }
}

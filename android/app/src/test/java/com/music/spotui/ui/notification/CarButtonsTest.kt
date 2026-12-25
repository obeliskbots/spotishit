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

package com.music.spotui.ui.notification

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.TrackRepeat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The buttons a car shows for songs that are not in the catalog. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarButtonsTest {

    private fun buttons(song: SongsModel?): List<String> =
        SessionButtons.car(song, liked = false, TrackRepeat.OFF, radioOn = false).map { it.sessionCommand!!.customAction }

    private fun song(url: String, trackId: String = "") =
        SongsModel(id = 7, title = "Title", album = "", singer = "Artist", coverUri = "", url = url, spotifyTrackId = trackId)

    @Test
    fun aSongOfTheCatalogHasLikeAndRadio() {
        val all = buttons(song("https://open.spotify.com/track/$TRACK", TRACK))
        assertEquals(4, all.size)
        assertEquals("before a song is known", all, buttons(null))
    }

    @Test
    fun aSongThatCannotBeSavedHasNeitherLikeNorRadio() {
        val all = buttons(null)
        for (url in listOf("episode:$TRACK", "content://media/external/audio/media/5")) {
            assertEquals(url, all.subList(1, 3), buttons(song(url)))
        }
    }

    @Test
    fun aSongOfAnotherEngineCanBeLikedButHasNoRadio() {
        for (url in listOf("server:org.example.music/item", "catalog:org.example.music/item", "https://music.youtube.com/watch?v=dQw4w9WgXcQ")) {
            assertEquals(url, buttons(null).dropLast(1), buttons(song(url)))
        }
    }

    private companion object {
        const val TRACK = "3n3Ppam7vgaVa1iaRUc9Lp"
    }
}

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

package com.music.spotui.di

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks which texts [ArtworkBackfill] takes for a Spotify id. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpotifyIdFormTest {
    private val id = "3n3Ppam7vgaVa1iaRUc9Lp"

    private fun song(spotifyTrackId: String = "", url: String = "") =
        SongsModel(id = 1, title = "Song", album = "", singer = "Ada", coverUri = "", url = url, spotifyTrackId = spotifyTrackId)

    @Test
    fun anIdIsTwentyTwoLettersAndDigits() {
        val form = Regex("[A-Za-z0-9]{22}")
        val texts = listOf(id, "", id.drop(1), id + "a", "$id\n", id.replace('7', '-'), id.replace('7', '\u0667'), id.replace('n', '\u00f1'), " $id".take(22))
        for (text in texts) assertEquals(text, form.matches(text), ArtworkBackfill.isSpotifyId(text))
        // Every character of the first 256 decides as it does in the expression.
        for (code in 0..255) {
            val text = id.dropLast(1) + code.toChar()
            assertEquals("character $code", form.matches(text), ArtworkBackfill.isSpotifyId(text))
        }
    }

    @Test
    fun theIdComesFromTheSongOrItsAddress() {
        assertEquals(id, ArtworkBackfill.extractSpotifyTrackId(song(spotifyTrackId = " $id ")))
        assertEquals(id, ArtworkBackfill.extractSpotifyTrackId(song(url = "spotify:track:$id|Song|Ada")))
        assertEquals("", ArtworkBackfill.extractSpotifyTrackId(song(spotifyTrackId = "local", url = "content://media/1")))
        assertEquals("", ArtworkBackfill.extractSpotifyTrackId(null))
    }
}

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
import androidx.media3.common.util.UnstableApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalSong
import com.music.spotui.meaning.SongMeanings
import com.music.spotui.modes.AppModes
import com.music.spotui.ui.notification.SessionButtons
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** With only the phone's own music, nothing is offered that needs Spotify. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuffleModesOfferedTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun spotifyAgain() {
        AppModes.setModes(context, spotify = true, local = false, chosen = false)
    }

    private fun song(url: String, artist: String) =
        SongsModel(id = 7, title = "Title", album = "", singer = artist, coverUri = "", url = url)

    private fun notification(): List<String> =
        SessionButtons.phone(context, song(FILE, "Artist"), liked = false).mapNotNull { it.sessionCommand?.customAction }

    @Test
    fun smartShuffleNeedsSpotify() {
        AppModes.setModes(context, spotify = false, local = true)
        assertEquals(SpotifyShuffleMode.SHUFFLE, SpotifyShuffleMode.OFF.next(context))
        assertEquals(SpotifyShuffleMode.OFF, SpotifyShuffleMode.SHUFFLE.next(context))
        assertEquals("chosen before Spotify was switched off", SpotifyShuffleMode.OFF, SpotifyShuffleMode.SMART_SHUFFLE.next(context))
        assertFalse(SessionButtons.ACTION_SMART_SHUFFLE in notification())

        AppModes.setModes(context, spotify = true, local = true)
        assertEquals(SpotifyShuffleMode.SMART_SHUFFLE, SpotifyShuffleMode.SHUFFLE.next(context))
        assertEquals(SpotifyShuffleMode.OFF, SpotifyShuffleMode.SMART_SHUFFLE.next(context))
        assertTrue(SessionButtons.ACTION_SMART_SHUFFLE in notification())
    }

    @Test
    fun aFileWithoutAnArtistHasNoMeaningToLookUp() {
        assertTrue("a file with its tags is found by them", SongMeanings.canExplain(song(FILE, "Artist")))
        assertFalse(SongMeanings.canExplain(song(FILE, LocalSong.UNKNOWN_ARTIST)))
        assertFalse(SongMeanings.canExplain(song("episode:1", "Artist")))
    }

    private companion object {
        const val FILE = "content://media/external/audio/media/5"
    }
}

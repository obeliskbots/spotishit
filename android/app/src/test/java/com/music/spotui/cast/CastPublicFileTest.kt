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

package com.music.spotui.cast

import android.app.Application
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.Podcasts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a speaker is given for audio that is not on the phone and that its publisher offers to everybody. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CastPublicFileTest {
    private val context = RuntimeEnvironment.getApplication()
    private val before = Podcasts.audioSource

    @After
    fun restore() {
        Podcasts.audioSource = before
    }

    @Test
    fun anEpisodeIsReadFromItsPublisher() {
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio(url = "https://podcast.example/$it.mp3?x=1", format = "MP3_128")) }
        assertEquals("https://podcast.example/cast-one.mp3?x=1" to "audio/mpeg", CastMediaServer.publicFile(context, song("episode:cast-one")))
    }

    @Test
    fun aSongHasNoPublicFile() {
        assertNull(CastMediaServer.publicFile(context, song("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC")))
    }

    @Test
    fun theTypeComesFromTheFormatOrTheAddress() {
        assertEquals("audio/mp4", CastMediaServer.publicType("https://a.example/x", "AAC_24"))
        assertEquals("audio/mp4", CastMediaServer.publicType("https://a.example/x.m4a?t=1", ""))
        assertEquals("audio/mpeg", CastMediaServer.publicType("https://a.example/x", ""))
    }

    private fun song(url: String) = SongsModel(1, "Title", "Album", "Someone", "", url)
}

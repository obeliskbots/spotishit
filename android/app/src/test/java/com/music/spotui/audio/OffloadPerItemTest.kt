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
package com.music.spotui.audio

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** Verifies that hardware offload follows the song a player holds, whichever songs it held before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OffloadPerItemTest {
    private var item: MediaItem? = null
    private var parameters = TrackSelectionParameters.DEFAULT
    private val active = SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }
    private var before: Any? = null

    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
        when (method.name) {
            "getApplicationLooper" -> Looper.getMainLooper()
            "getCurrentMediaItem" -> item
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getTrackSelectionParameters" -> parameters
            "setTrackSelectionParameters" -> { parameters = args[0] as TrackSelectionParameters; null }
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            else -> error("Unexpected call: ${method.name}")
        }
    } as ExoPlayer

    private val direct = MediaItem.Builder().setUri("https://example.org/a.mp4")
        .setCustomCacheKey("spotishit-protected:0123").build()
    private val saved = MediaItem.fromUri("file:///data/copy.m4a")

    private fun offloadFor(next: MediaItem): Int {
        item = next
        SongPlayer.applyAudioOffloadForPlayer(RuntimeEnvironment.getApplication(), player)
        return parameters.audioOffloadPreferences.audioOffloadMode
    }

    @Before
    fun setUp() {
        before = active.get(SongPlayer)
        active.set(SongPlayer, player)
    }

    @After
    fun tearDown() {
        active.set(SongPlayer, before)
    }

    @Test
    fun onlyDirectItemsAreDirect() {
        assertTrue(AudioOffloadPolicy.isDirectItem(direct))
        assertFalse(AudioOffloadPolicy.isDirectItem(saved))
        assertFalse(AudioOffloadPolicy.isDirectItem(null))
    }

    @Test
    fun aSavedCopyAfterADirectSongUsesTheHardwareAgain() {
        assertEquals(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED, offloadFor(saved))
        assertEquals(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED, offloadFor(direct))
        assertEquals(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED, offloadFor(saved))
    }
}

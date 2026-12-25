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
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.online
import com.music.spotui.stream.ProviderBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Leaving the app with a paused song ends the preparation of the next one; Play has to ask for it again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NextOfferTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val earlier: ProviderBridge? = ReflectionHelpers.getStaticField(ProviderBridge.Installed::class.java, "bridge")
    private val state = CurrentSongState()
    private lateinit var player: ExoPlayer

    /** The songs after which a next one was offered. */
    private val offeredAfter = mutableListOf<Int>()
    private var ended = false

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        online(context)
        ProviderBridge.install(object : ProviderBridge {
            override fun nextOfferEnded() = ended
            override fun next(context: Context, queue: Any?, id: Int) {
                offeredAfter += id
                ended = false
            }
        })
        player = ExoPlayer.Builder(context).build()
        SongPlayer.appCtx = context
        state.updateQueue(listOf(song(1), song(2)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 0, "Album")
        SongPlayer.bindState(state)
        field("player").set(SongPlayer, player)
    }

    @After
    fun tearDown() {
        ProviderBridge.install(earlier)
        field("player").set(SongPlayer, null)
        field("boundState").set(null, null)
        SongPlayer.appCtx = null
        player.release()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun playAsksForTheNextSongAgainAfterTheAppWasLeftPaused() {
        val listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
            .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(player) as Player.Listener
        listener.onIsPlayingChanged(true)
        assertEquals("its offer still stands", emptyList<Int>(), offeredAfter)
        listener.onIsPlayingChanged(false)
        ended = true
        listener.onIsPlayingChanged(true)
        assertEquals(listOf(1), offeredAfter)
        listener.onIsPlayingChanged(false)
        listener.onIsPlayingChanged(true)
        assertEquals("once is enough", listOf(1), offeredAfter)
    }

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun song(id: Int) = SongsModel(
        id = id, title = "Song $id", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'), durationMs = 200_000,
    )
}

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
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A song that is started after another app has taken the sound: the player reports a new reason for
 * the pause that lasts, which must not count as a pause by the listener. It would end the wait for
 * the connection, and the song would never start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LostSoundPauseTest {
    private val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
    private val token = 8_000_000_000L

    @Before
    fun setUp() {
        field("player").set(null, player)
        field("currentRequestToken").setLong(null, token)
        field("userPausedRequestToken").setLong(null, -1L)
    }

    @After
    fun tearDown() {
        SongPlayer.stop()
        field("player").set(null, null)
        field("currentRequest").set(null, "")
        field("userPausedRequestToken").setLong(null, -1L)
        player.release()
    }

    @Test
    fun aNewReasonForALastingPauseIsNotAPauseByTheListener() {
        val listener = listener()
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(-1L, field("userPausedRequestToken").getLong(null))

        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(token, field("userPausedRequestToken").getLong(null))
    }

    @Test
    fun aSongThatGetsNoAudioFocusWaitsPausedInsteadOfLookingForAnotherSource() {
        val loaded = loadedPlayer()
        startWatch(loaded)
        idle(3_000)
        assertTrue("a silent start is still waited for", SongPlayer.awaitingStart)

        listener(loaded).onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        idle(500)
        assertFalse(SongPlayer.awaitingStart)
        assertEquals("paused, so nothing starts it again", token, field("userPausedRequestToken").getLong(null))
    }

    @Test
    fun focusLostWithTheSongBeforeDoesNotEndTheNextStart() {
        val loaded = loadedPlayer()
        val listener = listener(loaded)
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        // SongPlayer pauses the player once more to load the next song.
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        startWatch(loaded)
        idle(3_000)
        assertTrue(SongPlayer.awaitingStart)
    }

    /** A player that has its song loaded and is paused. */
    private fun loadedPlayer(): ExoPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
        when (method.name) {
            "getPlaybackState" -> Player.STATE_READY
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    private fun startWatch(loaded: ExoPlayer) {
        val query = "https://example.test/song"
        field("player").set(null, loaded)
        field("currentRequest").set(null, query)
        val identity = SongPlayer::class.java.declaredMethods.first { it.name == "newNativePlaybackIdentity" }
            .apply { isAccessible = true }.invoke(SongPlayer, query, null)
        @Suppress("UNCHECKED_CAST")
        (field("nativeIdentityByPlayer").get(null) as MutableMap<ExoPlayer, Any>)[loaded] = identity
        SongPlayer::class.java.declaredMethods.first { it.name == "watchStart" }.apply { isAccessible = true }
            .invoke(SongPlayer, RuntimeEnvironment.getApplication(), query, token, SystemClock.elapsedRealtime(), false)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun listener(owner: ExoPlayer = player): Player.Listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
        .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(owner) as Player.Listener

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}

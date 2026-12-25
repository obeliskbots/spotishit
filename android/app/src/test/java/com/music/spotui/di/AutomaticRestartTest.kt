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
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the app does by itself with a song that ran out of audio or whose stream failed: a slow
 * stream is waited for, and nothing starts the music again during a phone call or over another
 * app that took the sound.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutomaticRestartTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val query = "https://example.test/song"
    private val token = 8_100_000_000L
    private var state = Player.STATE_BUFFERING
    private var bufferedMs = 30_000L
    private var playWhenReady = true
    private var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private val player = player()

    @Before
    fun setUp() {
        SongPlayer.appCtx = app
        field("player").set(null, player)
        field("currentRequest").set(null, query)
        field("currentRequestToken").setLong(null, token)
        field("userPausedRequestToken").setLong(null, -1L)
        field("awaitingStart").setBoolean(null, false)
        val identity = SongPlayer::class.java.declaredMethods.first { it.name == "newNativePlaybackIdentity" }
            .apply { isAccessible = true }.invoke(SongPlayer, query, null)
        @Suppress("UNCHECKED_CAST")
        (field("nativeIdentityByPlayer").get(null) as MutableMap<ExoPlayer, Any>)[player] = identity
    }

    @After
    fun tearDown() {
        audio().mode = AudioManager.MODE_NORMAL
        SongPlayer.stop()
        field("player").set(null, null)
        field("currentRequest").set(null, "")
        field("userPausedRequestToken").setLong(null, -1L)
        SongPlayer.appCtx = null
    }

    @Test
    fun aSlowStreamThatStillBringsAudioIsWaitedFor() {
        listener().onPlaybackStateChanged(Player.STATE_BUFFERING)
        repeat(20) { bufferedMs += 200L; idle(1_000L) }
        assertEquals("the stream was opened again", token, SongPlayer.currentToken())

        // No more audio: the song is opened again.
        idle(14_000L)
        assertNotEquals(token, SongPlayer.currentToken())
    }

    @Test
    fun aStreamThatBringsNothingFailsAsBefore() {
        listener().onPlaybackStateChanged(Player.STATE_BUFFERING)
        idle(11_000L)
        assertEquals(token, SongPlayer.currentToken())
        idle(3_000L)
        assertNotEquals(token, SongPlayer.currentToken())
    }

    @Test
    fun aSongThatFailedDuringACallGoesOnAfterIt() {
        audio().mode = AudioManager.MODE_IN_CALL
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        fail()
        val held = SongPlayer.currentToken()
        assertTrue("the song waits", recovering())
        idle(60_000L)
        assertEquals("nothing started during the call", held, SongPlayer.currentToken())
        assertTrue(recovering())

        audio().mode = AudioManager.MODE_NORMAL
        idle(2_000L)
        assertNotEquals("the song goes on after the call", held, SongPlayer.currentToken())
    }

    @Test
    fun aSongIsNotStartedOverTheAppThatTookTheSound() {
        val listener = listener()
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        listener.onPlayerError(error())
        assertEquals("opened again only as a paused song", SongPlayer.currentToken(), field("userPausedRequestToken").getLong(null))
        assertFalse(recovering())
    }

    private fun fail() {
        field("pluginStreamQuery").set(null, null)
        listener().onPlayerError(error())
    }

    private fun error() = PlaybackException("cut", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

    private fun recovering() = (field("networkRecoveryJob").get(null) as kotlinx.coroutines.Job?)?.isActive == true

    private fun SongPlayer.currentToken() = field("currentRequestToken").getLong(null)

    private fun audio() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** A player whose state is set by the test. */
    private fun player(): ExoPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
        when (method.name) {
            "getPlaybackState" -> state
            "getPlayWhenReady" -> playWhenReady
            "getBufferedPosition" -> bufferedMs
            "getCurrentPosition" -> 30_000L
            "getPlaybackSuppressionReason" -> suppression
            "getCurrentMediaItem" -> MediaItem.Builder().setUri(Uri.parse(query)).build()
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

    private fun listener(): Player.Listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
        .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(player) as Player.Listener

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}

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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks which of two players may use the audio chip, and when a player keeps decoded sound. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerOffloadTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val offload = PlayerOffload(scope)
    private val activeField = SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }
    private var earlierPlayer: Any? = null

    /** A player that holds a saved copy and remembers whether it may use the audio chip. */
    private class FakePlayer {
        var playing = false
        private var parameters = TrackSelectionParameters.DEFAULT
        val usesChip: Boolean
            get() = parameters.audioOffloadPreferences.audioOffloadMode == AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        val exo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
            when (method.name) {
                "getApplicationLooper" -> Looper.getMainLooper()
                "getCurrentMediaItem" -> MediaItem.fromUri("file:///data/copy.m4a")
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getPlaybackState" -> Player.STATE_READY
                "isPlaying" -> playing
                "getTrackSelectionParameters" -> parameters
                "setTrackSelectionParameters" -> { parameters = args[0] as TrackSelectionParameters; null }
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args[0]
                else -> error("Unexpected call: ${method.name}")
            }
        } as ExoPlayer
    }

    private val active = FakePlayer()
    private val standby = FakePlayer()

    @Before
    fun setUp() {
        earlierPlayer = activeField.get(SongPlayer)
        activeField.set(SongPlayer, active.exo)
        SongPlayer.appCtx = app
        offload.refresh()
        assertTrue(active.usesChip)
    }

    @After
    fun tearDown() {
        scope.cancel()
        activeField.set(SongPlayer, earlierPlayer)
        SongPlayer.appCtx = null
    }

    @Test
    fun aStandbyUsesTheChipOnlyWhenItTakesOver() {
        offload.applyTo(app, standby.exo, promoting = false)
        assertFalse(standby.usesChip)

        offload.prepareBoundary(app, standby.exo)
        assertTrue(standby.usesChip)
        assertFalse("another player was prepared", offload.takeBoundary(active.exo))

        offload.prepareBoundary(app, standby.exo)
        assertTrue(offload.takeBoundary(standby.exo))
        assertFalse("the choice is used up", offload.takeBoundary(standby.exo))
    }

    @Test
    fun aSeekKeepsDecodedSoundUntilTheNextTrack() {
        offload.holdForSeek()
        assertFalse(active.usesChip)
        offload.refresh()
        assertFalse("still the same track", active.usesChip)

        offload.releaseHold(standby.exo)
        offload.refresh()
        assertFalse("the hold of another player", active.usesChip)

        offload.releaseHold(active.exo)
        offload.refresh()
        assertTrue(active.usesChip)
    }

    @Test
    fun aPausedSongGetsANewOutputAfterTheOldOneClosed() {
        offload.renewPaused()
        assertFalse("the old output closes", active.usesChip)
        awaitChip(true)
        offload.refresh()
        assertTrue(active.usesChip)
    }

    @Test
    fun aSongPlayedAgainMeanwhileStaysDecoded() {
        offload.renewPaused()
        active.playing = true
        awaitChip(false)
        offload.refresh()
        assertFalse(active.usesChip)
    }

    /** Lets the time for the closing output pass and checks what the active player uses then. */
    private fun awaitChip(expected: Boolean) {
        val until = System.currentTimeMillis() + 10_000L
        while (scopeIsBusy()) {
            assertTrue("the renewal did not end", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            Thread.sleep(5)
        }
        assertTrue(active.usesChip == expected)
    }

    private fun scopeIsBusy() = scope.coroutineContext[kotlinx.coroutines.Job]!!.children.any()
}

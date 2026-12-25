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

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.music.spotui.di.CurrentSongState
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The events of the phone's player that the media session needs to count the position on the lock screen. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackSessionEventsTest {
    private val listeners = ArrayList<Player.Listener>()
    private var playing = true
    private var suppressed = Player.PLAYBACK_SUPPRESSION_REASON_NONE

    /** A player that knows only what the test sets. */
    private val base = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "addListener" -> listeners.add(args[0] as Player.Listener).let { null }
            "isPlaying" -> playing
            "getPlaybackSuppressionReason" -> suppressed
            else -> null
        }
    } as Player

    /** The player as the media session gets it. */
    private fun sessionPlayer(): Player {
        val service = PlaybackService().apply { currentSongState = CurrentSongState() }
        return PlaybackService::class.java.getDeclaredMethod("wrap", Player::class.java).apply { isAccessible = true }
            .invoke(service, base) as Player
    }

    @Test
    fun theSessionHearsThatACallHoldsTheAudioAndThatTheSpeedChanged() {
        val heard = ArrayList<Any>()
        sessionPlayer().addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                heard += isPlaying
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                heard += playbackSuppressionReason
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                heard += playbackParameters.speed
            }
        })
        playing = false
        suppressed = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        for (listener in listeners) {
            listener.onPlaybackSuppressionReasonChanged(suppressed)
            listener.onIsPlayingChanged(playing)
            listener.onPlaybackParametersChanged(PlaybackParameters(1.5f))
        }
        assertEquals(listOf<Any>(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, false, 1.5f), heard)
    }
}

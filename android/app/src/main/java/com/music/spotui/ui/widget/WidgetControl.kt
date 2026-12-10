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

package com.music.spotui.ui.widget

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.music.spotui.ui.notification.PlaybackService

/**
 * Carries out the widget's play, previous and next taps, then finishes without showing anything.
 *
 * It is an activity rather than a broadcast receiver because Android does not deliver widget
 * broadcasts to a force-stopped app, while a widget tap that starts an activity still works. The
 * activity connects to the media session of [PlaybackService] (starting the service when it is not
 * running), sends the command and disconnects, so the buttons also work after a force-stop or a
 * reboot, when the last session is restored from storage.
 */
class WidgetControl : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action
        val app = applicationContext
        val handler = Handler(Looper.getMainLooper())
        val connecting = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java)),
        ).buildAsync()
        var released = false

        fun release() {
            if (released) return
            released = true
            handler.removeCallbacksAndMessages(null)
            MediaController.releaseFuture(connecting)
            finish()
        }

        connecting.addListener({
            try {
                val controller = connecting.get()
                when (action) {
                    ACTION_PLAY_PAUSE -> {
                        // Playback of a restored session starts asynchronously. The connection stays
                        // open until the player reports playing, or until the bound below, so the
                        // service is not stopped while it is still starting.
                        controller.addListener(object : Player.Listener {
                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (isPlaying) release()
                            }
                        })
                        controller.sendCustomCommand(
                            SessionCommand(SpotishitWidgets.TOGGLE_COMMAND, Bundle.EMPTY),
                            Bundle.EMPTY,
                        )
                        handler.postDelayed({ release() }, MAX_START_WAIT_MS)
                        return@addListener
                    }
                    ACTION_PREVIOUS -> controller.seekToPreviousMediaItem()
                    ACTION_NEXT -> controller.seekToNextMediaItem()
                }
            } catch (error: Exception) {
                Log.w(TAG, "The widget control could not reach playback", error)
            }
            // The connection stays open briefly so the command is delivered before it is released.
            handler.postDelayed({ release() }, RELEASE_DELAY_MS)
        }, ContextCompat.getMainExecutor(app))
    }

    companion object {
        /** Action of the play or pause button. */
        const val ACTION_PLAY_PAUSE = "com.music.spotui.widget.PLAY_PAUSE"

        /** Action of the previous button. */
        const val ACTION_PREVIOUS = "com.music.spotui.widget.PREVIOUS"

        /** Action of the next button. */
        const val ACTION_NEXT = "com.music.spotui.widget.NEXT"

        private const val TAG = "WidgetControl"
        private const val RELEASE_DELAY_MS = 1000L

        /** Longest time a play tap keeps the connection open while a restored session starts. */
        private const val MAX_START_WAIT_MS = 30000L
    }
}

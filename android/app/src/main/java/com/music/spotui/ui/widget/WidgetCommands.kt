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

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
 * The commands a widget tap sends to playback, and how they get there.
 *
 * While PlaybackService runs, a tap is a broadcast to [WidgetActionReceiver], which calls the
 * service's [handler] directly in this process, so the widget reacts at once. When the service is
 * not running, the tap starts [WidgetControl] instead, which connects to the media session (which
 * starts the service and restores the last session) and sends the same command as a custom session
 * command.
 */
internal object WidgetCommands {
    /** The custom session command that carries a widget command. Accepted from this package only. */
    const val SESSION_COMMAND = "com.music.spotui.widget.COMMAND"

    const val EXTRA_ACTION = "wgt_action"
    const val EXTRA_KIND = "wgt_kind"
    const val EXTRA_ID = "wgt_id"
    const val EXTRA_NAME = "wgt_name"
    const val EXTRA_ARTIST = "wgt_artist"
    const val EXTRA_INDEX = "wgt_index"
    const val EXTRA_IDS = "wgt_ids"

    /** Play or pause; with nothing to resume it starts the picks for this time of day. */
    const val TOGGLE = "toggle"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val LIKE = "like"
    const val SHUFFLE = "shuffle"
    const val REPEAT = "repeat"

    /** Plays a playlist, album, artist or Liked Songs, named by the kind, id, name and artist extras. */
    const val PLAY_ITEM = "play_item"

    /** Plays the songs in [EXTRA_IDS], starting at [EXTRA_INDEX]. */
    const val PLAY_TRACKS = "play_tracks"

    /** Plays the queued row that [EXTRA_ID] names (see [WidgetUpNext.resolve]). */
    const val SKIP_TO = "skip_to"

    /** Starts the DJ with the vibe for the time of the tap, or stops it when it is playing. */
    const val DJ = "dj"

    /** Ends what the DJ is saying now; the song it introduced plays on. */
    const val DJ_SKIP = "dj_skip"

    /**
     * Carries out a command inside PlaybackService. Set by the service while it runs and called on
     * the main thread.
     */
    @Volatile
    var handler: ((Bundle) -> Unit)? = null

    /** The arguments for [action] with the given extras. */
    fun args(action: String, vararg extras: Pair<String, Any?>): Bundle = Bundle().apply {
        putString(EXTRA_ACTION, action)
        for ((key, value) in extras) {
            when (value) {
                is String -> putString(key, value)
                is Int -> putInt(key, value)
                is Array<*> -> putStringArray(key, value.filterIsInstance<String>().toTypedArray())
            }
        }
    }

    /**
     * The tap intent for a command. [key] tells apart taps with the same action, such as the
     * covers of one row, so each keeps its own extras.
     */
    fun pending(context: Context, args: Bundle, key: String, serviceRunning: Boolean): PendingIntent {
        val action = "com.music.spotui.widget.CMD:" + args.getString(EXTRA_ACTION) + ":" + key
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (serviceRunning) {
            val intent = Intent(context, WidgetActionReceiver::class.java)
                .setAction(action)
                .putExtras(args)
            PendingIntent.getBroadcast(context, action.hashCode(), intent, flags)
        } else {
            val intent = Intent(context, WidgetControl::class.java)
                .setAction(action)
                .putExtras(args)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            PendingIntent.getActivity(context, action.hashCode(), intent, flags)
        }
    }

    /** Runs [args] in the service when it is running here. Returns false when it is not. */
    fun runInProcess(args: Bundle): Boolean {
        val target = handler ?: return false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            target(args)
        } else {
            Handler(Looper.getMainLooper()).post { target(args) }
        }
        return true
    }

    /**
     * Connects to the media session, which starts PlaybackService when it is not running, sends
     * [args] as [SESSION_COMMAND], calls [sent] once the command was handed over (or could not
     * be) and [done] when the connection is released. A command that starts playback keeps the
     * connection until the player plays, or for at most 30 seconds, so the service is not stopped
     * while a restored session is still starting.
     */
    fun viaSession(context: Context, args: Bundle, sent: () -> Unit = {}, done: () -> Unit = {}) {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        val connecting = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java)),
        ).buildAsync()
        var released = false
        fun release() {
            if (released) return
            released = true
            main.removeCallbacksAndMessages(connecting)
            MediaController.releaseFuture(connecting)
            done()
        }
        connecting.addListener({
            val action = args.getString(EXTRA_ACTION)
            try {
                val controller = connecting.get()
                controller.sendCustomCommand(SessionCommand(SESSION_COMMAND, Bundle.EMPTY), args)
                sent()
                if (action in STARTS_PLAYBACK) {
                    controller.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying) main.postDelayed({ release() }, RELEASE_DELAY_MS)
                        }
                    })
                    main.postAtTime({ release() }, connecting, android.os.SystemClock.uptimeMillis() + MAX_START_WAIT_MS)
                    return@addListener
                }
            } catch (error: Exception) {
                Log.w(TAG, "The widget command could not reach playback", error)
                sent()
            }
            main.postAtTime({ release() }, connecting, android.os.SystemClock.uptimeMillis() + RELEASE_DELAY_MS)
        }, ContextCompat.getMainExecutor(app))
    }

    private const val TAG = "SpotishitWidgets"
    private const val RELEASE_DELAY_MS = 1000L
    private const val MAX_START_WAIT_MS = 30000L
    private val STARTS_PLAYBACK = setOf(TOGGLE, PLAY_ITEM, PLAY_TRACKS, DJ, NEXT, PREVIOUS, SKIP_TO)
}

/**
 * Receives the taps of a widget whose last update was made while PlaybackService was running.
 * When the service has stopped since, the command goes through the media session instead.
 */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WidgetRefreshPlan.ACTION_REFRESH) {
            val pending = goAsync()
            if (WidgetRefreshPlan.showsHome(context)) com.music.spotui.MyApplication.instance.loadHome()
            SpotishitWidgets.refresh(context) { runCatching { pending.finish() } }
            return
        }
        val args = intent.extras ?: return
        if (WidgetCommands.runInProcess(args)) return
        // The open session connection keeps the process alive, so the broadcast can end as soon
        // as the command is handed over.
        val pending = goAsync()
        WidgetCommands.viaSession(context, args, sent = { runCatching { pending.finish() } })
    }
}

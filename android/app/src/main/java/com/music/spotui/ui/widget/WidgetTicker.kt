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

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import com.music.spotui.R
import com.music.spotui.lyrics.SpicyPerformance
import kotlin.math.min

/**
 * Moves the progress bars and the lyrics of the placed widgets with small partial updates, and
 * lets the widgets be compared with the live state. It runs while the service runs, the screen is
 * on and widgets are placed. Main thread only.
 */
internal object WidgetTicker {
    private const val TAG = "SpotishitWidgets"

    /** How often the ticker compares the widgets with the live state while nothing else needs it. */
    private const val WATCH_MS = 1_500L

    /** How often the ticker compares the widgets with the live state while playback is paused. */
    private const val PAUSED_WATCH_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private var tickerRunning = false

    /** The second of the track the progress bars were last moved to. */
    private var tickSecond = -1L

    /** When the next tick is due, in [SystemClock.uptimeMillis] time; 0 when none is planned. */
    private var tickDueAt = 0L

    private var screenReceiver: BroadcastReceiver? = null

    /** Registered by [watchFront]; null until then. Main thread only. */
    private var frontWatcher: android.app.Application.ActivityLifecycleCallbacks? = null

    /**
     * Runs on the main thread while the screen is on, the service runs and widgets are placed.
     * While music plays it moves the progress bars each second and the lyrics exactly when the
     * next word, part or line starts; at any time it checks the widgets against the live state.
     */
    private val tick = object : Runnable {
        override fun run() {
            val app = SpotishitWidgets.appContext ?: return
            if (!tickerRunning) return
            WidgetPlayback.capture()
            SpotishitWidgets.ensureLyrics(app)
            SpotishitWidgets.check(app)
            val playing = WidgetPlayback.live?.playing ?: WidgetState.prefs(app).getBoolean(WidgetState.KEY_PLAYING, false)
            if (tickDueAt > 0L && Log.isLoggable(TAG, Log.DEBUG)) {
                val late = SystemClock.uptimeMillis() - tickDueAt
                Log.d(TAG, "tick late=$late position=${WidgetPlayback.positionMs} reported=${WidgetPlayback.reportedMs}")
            }
            // While paused nothing moves, and play, pause, snapshot and DJ changes restart the
            // ticker at once, so the comparison with the live state runs less often. While
            // Spotishit's own screen is in front, the launcher and its widgets are covered, so no
            // progress or lyric moves are sent and the comparison runs at the paused rate too;
            // when the app is hidden the ticker restarts at once (see watchFront).
            val inFront = SpicyPerformance.inFront()
            val limit = if (playing && !inFront) WATCH_MS else PAUSED_WATCH_MS
            var wait = limit
            if (playing && !inFront) wait = min(wait, sendMoves(app))
            // Planned against the time the position was read, so the work of this tick does not
            // push the next change later.
            val now = SystemClock.uptimeMillis()
            val base = if (now - WidgetPlayback.positionUptime in 0L..200L) WidgetPlayback.positionUptime else now
            tickDueAt = maxOf(now + 10L, base + wait.coerceIn(20L, limit))
            main.postAtTime(this, tickDueAt)
        }
    }

    /** Sends the progress and lyrics changes as small partial updates; returns the wait until the next change. */
    private fun sendMoves(app: Context): Long {
        val manager = AppWidgetManager.getInstance(app)
        val liveSetting = WidgetConfig.live(app)
        val second = WidgetPlayback.positionMs / 1000L
        val moveProgress = liveSetting != WidgetConfig.LIVE_OFF && second != tickSecond &&
            (liveSetting != WidgetConfig.LIVE_SAVER || second % 5L == 0L || tickSecond < 0L)
        if (moveProgress) tickSecond = second
        val value = WidgetLayoutRules.progress(WidgetPlayback.positionMs, WidgetPlayback.durationMs)
        val elapsed = WidgetLayoutRules.time(WidgetPlayback.positionMs)
        val total = WidgetLayoutRules.time(WidgetPlayback.durationMs)
        var wait = Long.MAX_VALUE
        var progressShown = false
        for ((id, entry) in SpotishitWidgets.drawn) {
            var views: RemoteViews? = null
            if (entry.progress) {
                progressShown = true
                if (moveProgress) {
                    views = RemoteViews(app.packageName, entry.layoutId)
                    views.setProgressBar(R.id.wgt_progress_l, 1000, value, false)
                    views.setProgressBar(R.id.wgt_progress_d, 1000, value, false)
                    if (entry.times) {
                        views.setTextViewText(R.id.wgt_elapsed, elapsed)
                        views.setTextViewText(R.id.wgt_duration, total)
                    }
                }
            }
            if (entry.lyrics != WidgetLyricsPages.LYRICS_NONE) {
                val frame = WidgetLyricsPages.frame(app, entry, WidgetPlayback.positionMs)
                frame?.let { wait = min(wait, it.waitMs) }
                val target = views ?: RemoteViews(app.packageName, entry.layoutId)
                val shownKey = entry.key
                if (WidgetLyricsPages.show(target, entry, frame, full = false)) {
                    views = target
                    // Timing trace, enabled with: adb shell setprop log.tag.SpotishitWidgets DEBUG
                    if (entry.key != shownKey && Log.isLoggable(TAG, Log.DEBUG)) {
                        Log.d(TAG, "lyric key=${entry.key} position=${WidgetPlayback.positionMs} start=${frame?.startMs}")
                    }
                }
            }
            views?.let { runCatching { manager.partiallyUpdateAppWidget(id, it) } }
        }
        // Line the progress updates up with the second boundaries of the track, so the time ticks evenly.
        if (progressShown && liveSetting != WidgetConfig.LIVE_OFF) wait = min(wait, 1000L - (WidgetPlayback.positionMs % 1000L) + 30L)
        return if (wait == Long.MAX_VALUE) WATCH_MS else wait
    }

    /**
     * Starts or stops the ticker for the current state: it runs while the service runs, the screen
     * is on and widgets are placed. Main thread only.
     */
    fun update(app: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { update(app) }
            return
        }
        SpotishitWidgets.attach(app)
        if (WidgetPlayback.serviceAlive && SpotishitWidgets.drawn.isNotEmpty()) watchScreen(app)
        val interactive = runCatching { app.getSystemService(PowerManager::class.java).isInteractive }.getOrDefault(true)
        val wanted = WidgetPlayback.serviceAlive && interactive && SpotishitWidgets.drawn.isNotEmpty()
        if (wanted) {
            // A change of state needs the next frame at once, not after the current wait.
            if (!tickerRunning) tickSecond = -1L
            tickerRunning = true
            main.removeCallbacks(tick)
            tickDueAt = 0L
            main.post(tick)
        } else if (tickerRunning) {
            stop()
        }
    }

    fun stop() {
        tickerRunning = false
        main.removeCallbacks(tick)
    }

    /** Stops the updates while the screen is off and redraws when it turns on. */
    private fun watchScreen(app: Context) {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    stop()
                } else {
                    WidgetPlayback.capture()
                    SpotishitWidgets.requestRender(app)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        }
    }

    /**
     * Restarts the ticker as soon as one of the app's screens stops and the app is no longer in
     * front, so the widgets show the current progress and lyrics right away although the ticker
     * runs at the slower paused rate while the app is in front. Main thread only.
     */
    fun watchFront(app: Context) {
        if (frontWatcher != null) return
        val application = app.applicationContext as? android.app.Application ?: return
        val watcher = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(activity: android.app.Activity) {
                // Posted, so every screen's own stop handling has reported the app hidden first.
                main.post {
                    if (tickerRunning && !SpicyPerformance.inFront()) {
                        main.removeCallbacks(tick)
                        // The progress moves on the first tick, also with the battery saving live setting.
                        tickSecond = -1L
                        tickDueAt = 0L
                        main.post(tick)
                    }
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(watcher)
        frontWatcher = watcher
    }
}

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

package com.music.spotui.playcount

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.music.spotui.MainActivity
import com.music.spotui.R
import com.music.spotui.stream.Lang

/**
 * A low-priority foreground service that runs only while Spotify Catchup sends plays. Its
 * notification says what happens and offers Pause, and it keeps the process alive while the app
 * is in the background, so a long list of plays is sent without the screen on. When Android does
 * not allow the service to start (for example while the app is in the background), Catchup goes on
 * without it for as long as the process lives.
 */
class CatchupService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    // The type is named in the manifest, which this check does not find for a class in another folder.
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                removeNotification(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                SpotifyCatchup.pause()
                stopForeground(STOP_FOREGROUND_REMOVE)
                removeNotification(this)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val line = Line(
            title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifEmpty { "Spotify Catchup" },
            text = intent?.getStringExtra(EXTRA_TEXT).orEmpty().ifEmpty { "Sending plays you missed to Spotify" },
            progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1,
        )
        val notification = build(this, line)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: Throwable) {
            Log.w(TAG, "catch-up notification not shown", error)
            stopSelf()
        }
        // Catchup's state is in its own files; a restarted service has nothing to resume by itself.
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android limits how long a data sync service may run each day; Catchup pauses and goes on later.
        SpotifyCatchup.pause()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val TAG = "SpotishitCatchup"
        private const val CHANNEL_ID = "spotishit_catchup"
        private const val NOTIFICATION_ID = 0x43A7
        private const val ACTION_STOP = "com.music.spotui.playcount.CATCHUP_STOP"
        private const val ACTION_PAUSE = "com.music.spotui.playcount.CATCHUP_PAUSE"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PROGRESS = "progress"

        /** Starts the service with [line] in its notification. Refusals by Android are logged and ignored. */
        fun start(context: Context, line: Line) {
            val app = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, CatchupService::class.java)
                        .putExtra(EXTRA_TITLE, line.title)
                        .putExtra(EXTRA_TEXT, line.text)
                        .putExtra(EXTRA_PROGRESS, line.progress),
                )
            }.onFailure { Log.i(TAG, "catch-up runs without its notification: ${it.javaClass.simpleName}") }
        }

        /** Changes the notification's lines and progress while the service runs. */
        fun update(context: Context, line: Line) {
            val app = context.applicationContext
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            runCatching { manager.notify(NOTIFICATION_ID, build(app, line)) }
        }

        /** Stops the service and removes its notification. */
        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching { app.startService(Intent(app, CatchupService::class.java).setAction(ACTION_STOP)) }
                .onFailure { runCatching { app.stopService(Intent(app, CatchupService::class.java)) } }
            removeNotification(app)
        }

        /**
         * Removes the notification when it is not a foreground service's notification. When Android
         * refused to start the service, [update] still posted the notification, and stopping the
         * foreground state alone would leave it shown. While the service is in the foreground the
         * system keeps the notification, and the service removes it when it stops.
         */
        private fun removeNotification(context: Context) {
            runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        }

        private fun build(context: Context, line: Line): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Spotify Catchup", NotificationManager.IMPORTANCE_LOW).apply {
                    description = Lang.t("Shown while Spotify Catchup sends plays that Spotify missed.")
                    setShowBadge(false)
                },
            )
            val open = PendingIntent.getActivity(
                context,
                0x43A7,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_OPEN_CATCHUP, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val pause = PendingIntent.getService(
                context,
                0x43A8,
                Intent(context, CatchupService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_release)
                .setContentTitle(line.title)
                .setContentText(Lang.view(line.text))
                .setSubText("Spotify Catchup")
                // Determinate while a play is sent; indeterminate while Spotify's page opens.
                .setProgress(100, line.progress.coerceIn(0, 100), line.progress < 0)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(open)
                .addAction(0, Lang.t("Stop"), pause)
                .build()
        }

        /**
         * What the notification shows: [title] (the song being sent, or "Spotify Catchup"),
         * [text] (what Catchup does now) and [progress] from 0 to 100, or -1 while unknown.
         */
        data class Line(val title: String, val text: String, val progress: Int)

        /** Set on the activity intent of the notification: the app opens the Catchup page. */
        const val EXTRA_OPEN_CATCHUP = "com.music.spotui.extra.OPEN_CATCHUP"
    }
}

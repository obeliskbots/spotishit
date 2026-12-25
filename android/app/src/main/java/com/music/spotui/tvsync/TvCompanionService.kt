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

package com.music.spotui.tvsync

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
 * Optional low-priority foreground service on Spotishit Mobile that keeps [PhoneCompanionServer]
 * reachable over Wi-Fi so a paired Spotishit TV can stream the phone's downloaded tracks even
 * while the phone screen is turned off.
 */
class TvCompanionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    // The type is named in the manifest, which this check does not find for a class in another folder.
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || TvMode.isTv(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val tvs = TvSyncStore.pairedTvs(this)
        val options = TvSyncStore.mobileSyncOptions(this)
        if (tvs.isEmpty() || !options.streamDownloadsToTv) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        PhoneCompanionServer.ensureStarted(this)
        val notification = buildNotification(tvs.first().tvName, tvs.size)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: IllegalStateException) {
            // Android 12 and later refuse this when the system restarts the service in the background after
            // the process ended. The next sync with a TV starts it again.
            Log.w(TAG, "companion service not restarted in the background", error)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun buildNotification(primaryTvName: String, tvCount: Int): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            Lang.t("Spotishit TV Companion"),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = Lang.t("Keeps local Wi-Fi sync and phone download streaming available for paired TVs.")
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val subtitle = if (tvCount == 1) {
            Lang.format("Ready to stream downloads to {}", primaryTvName)
        } else {
            Lang.format("Ready to stream downloads to {} paired TVs", tvCount)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_devices)
            .setContentTitle(Lang.t("Spotishit TV Companion"))
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val TAG = "SpotishitTvCompanion"
        private const val CHANNEL_ID = "spotishit_tv_companion"
        private const val NOTIFICATION_ID = 0x5456
        private const val ACTION_STOP = "com.music.spotui.tvsync.STOP_COMPANION"

        /** Starts or stops the companion service to match current pairing & streaming settings. */
        fun syncServiceState(context: Context) {
            if (TvMode.isTv(context)) return
            val app = context.applicationContext
            val tvs = TvSyncStore.pairedTvs(app)
            val options = TvSyncStore.mobileSyncOptions(app)
            if (tvs.isNotEmpty() && options.streamDownloadsToTv) {
                PhoneCompanionServer.ensureStarted(app)
                runCatching {
                    ContextCompat.startForegroundService(app, Intent(app, TvCompanionService::class.java))
                }
            } else {
                if (tvs.isEmpty()) PhoneCompanionServer.stop()
                runCatching {
                    app.startService(Intent(app, TvCompanionService::class.java).setAction(ACTION_STOP))
                }
            }
        }
    }
}

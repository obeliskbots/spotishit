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
package com.music.spotui.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.music.spotui.MainActivity
import com.music.spotui.R
import com.music.spotui.ui.widget.WidgetLinks
import java.util.Date

/** The notifications of the alarm. Their words come from [AlarmStore], which can be read before the first unlock. */
internal object AlarmNotices {
    const val RINGING = 0x41A7

    /** Another number than [RINGING], because Android opens a page only for a notification that is new. */
    const val WAITING = 0x41AB
    private const val ALONE = 0x41A8
    private const val SNOOZED = 0x41A9
    private const val MISSED = 0x41AA

    /** Without a sound of its own: [AlarmService] makes it. */
    private const val CHANNEL = "alarm"

    /** With the phone's alarm sound, for when the service is not allowed to start. */
    private const val CHANNEL_ALONE = "alarm_sound"

    /** The notification of the ringing alarm. [session] makes it a media notification, which Android shows without asking. */
    @SuppressLint("MissingPermission") // Only the phone has the alarm, and its manifest has the permission for a full screen.
    fun ringing(context: Context, song: String, session: MediaSession?): Notification {
        val words = AlarmStore.words(context)
        channel(context, words)
        val time = DateFormat.getTimeFormat(context).format(Date())
        if (session != null) {
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(words.alarm)
                .setContentText(song.ifEmpty { time })
                .setContentIntent(ringPage(context))
                .setFullScreenIntent(ringPage(context), true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .addAction(action(context, android.R.drawable.ic_media_pause, words.snooze, AlarmService.SNOOZE))
                .addAction(action(context, android.R.drawable.ic_menu_close_clear_cancel, words.stop, AlarmService.STOP))
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
                .build()
        }
        return builder(context, CHANNEL, words)
            .setContentTitle(words.alarm)
            .setContentText(song.ifEmpty { time })
            .setOnlyAlertOnce(true)
            .setSilent(false)
            .build()
    }

    /** Before the alarm, while the first song is looked for. */
    fun waiting(context: Context): Notification {
        val words = AlarmStore.words(context)
        channel(context, words)
        return NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_alarm).setContentTitle(words.alarm)
            .setContentIntent(openPage(context)).setSilent(true).setOngoing(true).setCategory(NotificationCompat.CATEGORY_ALARM).build()
    }

    /** The alarm as a notification alone, which repeats the phone's alarm sound until it is answered. */
    fun ringAlone(context: Context) {
        val words = AlarmStore.words(context)
        val channel = NotificationChannel(CHANNEL_ALONE, words.alarm, NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, ALARM_SOUND)
            enableVibration(true)
            vibrationPattern = AlarmService.VIBRATION
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notice = builder(context, CHANNEL_ALONE, words).setContentTitle(words.alarm)
            .setContentText(DateFormat.getTimeFormat(context).format(Date())).build()
        notice.flags = notice.flags or Notification.FLAG_INSISTENT
        post(context, ALONE, notice)
    }

    /** Whether [ringAlone] is heard now. */
    fun ringsAlone(context: Context): Boolean =
        runCatching { context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == ALONE } }.getOrDefault(false)

    /** Shows the [notice] of the ringing alarm where Android does not do so for the service. */
    fun show(context: Context, notice: Notification) = post(context, RINGING, notice)

    fun clearRinging(context: Context) = clear(context, RINGING)

    fun clearAlone(context: Context) = clear(context, ALONE)

    fun snoozed(context: Context, until: Long) {
        if (until == 0L) return
        val words = AlarmStore.words(context)
        channel(context, words)
        val time = DateFormat.getTimeFormat(context).format(Date(until))
        val notice = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(words.until.replace("{}", time))
            .setContentIntent(openPage(context))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true).setSilent(true)
            .addAction(0, words.stop, command(context, AlarmService.STOP))
            .build()
        post(context, SNOOZED, notice)
    }

    fun clearSnoozed(context: Context) = clear(context, SNOOZED)

    fun missed(context: Context, at: Long) {
        val words = AlarmStore.words(context)
        channel(context, words)
        val notice = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(words.missed)
            .setContentText(DateFormat.getTimeFormat(context).format(Date(at)))
            .setContentIntent(openPage(context))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()
        post(context, MISSED, notice)
    }

    fun clearMissed(context: Context) = clear(context, MISSED)

    /** Whether the listener sees a notification of the alarm. */
    fun allowed(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Whether the alarm can open its page over a locked phone. */
    fun allowedOnLock(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Opens the page of the alarm's settings. */
    fun openPage(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0x41A7,
        Intent(context, MainActivity::class.java).putExtra(WidgetLinks.EXTRA_KIND, WidgetLinks.KIND_BEDTIME).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun builder(context: Context, channel: String, words: AlarmWords) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentIntent(ringPage(context))
        .setFullScreenIntent(ringPage(context), true)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setOngoing(true)
        .addAction(0, words.snooze, command(context, AlarmService.SNOOZE))
        .addAction(0, words.stop, command(context, AlarmService.STOP))

    private fun action(context: Context, icon: Int, title: String, name: String): Notification.Action =
        Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, icon), title, command(context, name)).build()

    private fun ringPage(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 1, AlarmPage.intent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun command(context: Context, name: String): PendingIntent = PendingIntent.getService(
        context, 0, Intent(context, AlarmService::class.java).setAction(name), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun channel(context: Context, words: AlarmWords) {
        val channel = NotificationChannel(CHANNEL, words.alarm, NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    // The listener may have turned notifications off; the alarm rings all the same.
    @android.annotation.SuppressLint("MissingPermission")
    private fun post(context: Context, id: Int, notice: Notification) {
        runCatching { NotificationManagerCompat.from(context).notify(id, notice) }.onFailure { Log.w(MusicAlarm.TAG, "no notification", it) }
    }

    private fun clear(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)
}

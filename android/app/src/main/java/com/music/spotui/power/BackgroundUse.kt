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

package com.music.spotui.power

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.music.spotui.R
import com.music.spotui.stream.Lang

/**
 * Whether Android lets the app work in the background, the system pages where the listener
 * decides that, and the notification that names a restriction.
 *
 * Android keeps two separate settings. The restriction of background use ([restricted]) takes the
 * foreground state from the playback service as soon as the app leaves the screen, which ends the
 * music a few seconds later. The exemption from battery optimization ([exempt]) lets the app start
 * work while it is hidden. With both set, the system page shows the use as allowed although it is
 * refused; switching it off and on there sets both alike.
 */
object BackgroundUse {
    private const val PREFERENCES = "spotishit_background_use"
    private const val KEY_ASKED = "asked"
    private const val KEY_DISMISSED = "dismissed"
    private const val CHANNEL_ID = "background_use"
    private const val NOTIFICATION_ID = 0x5b6a

    /** How often the listener removes the notification before it is not posted again. */
    private const val MAX_DISMISSED = 2

    /** Android's page for the battery use of one app; not every phone has it. */
    private const val ACTION_APP_BATTERY = "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"

    /**
     * Whether background use of the app is restricted, so music stops when the app is left. The
     * setting exists since Android 9.
     */
    fun restricted(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

    /** Whether the app is exempt from battery optimization. */
    fun exempt(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Whether nothing keeps the app from working in the background. */
    fun allowed(context: Context): Boolean = exempt(context) && !restricted(context)

    /** What the listener reads about a restriction: its name, or what to do when the system page shows none. */
    fun message(context: Context): String =
        if (exempt(context)) Lang.t("Turn background use off and on") else Lang.t("Background use is restricted")

    /** What [request] opens. */
    enum class Step {
        /** Android's own question whether the app may always run in the background. */
        QUESTION,

        /** The system page for the battery use of the app. */
        PAGE,
    }

    /**
     * The step for an app that is not allowed everything. Android asks its question only while the
     * exemption is missing. From Android 16 on a yes lifts the restriction as well; before that it
     * adds the exemption alone, so the restriction is lifted on the page first.
     */
    internal fun step(restricted: Boolean, exempt: Boolean, sdk: Int = Build.VERSION.SDK_INT): Step =
        if (!exempt && (!restricted || sdk >= 36)) Step.QUESTION else Step.PAGE

    /** Asks the listener to allow what is missing, and returns what was opened for it. */
    @SuppressLint("BatteryLife")
    fun request(context: Context): Step {
        val step = step(restricted(context), exempt(context))
        val question = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app(context))
        open(context, if (step == Step.QUESTION) listOf(question) + pages(context) else pages(context))
        return step
    }

    /**
     * Opens the other step when the listener comes back from [first] and it settled only its own
     * part. A refusal opens nothing.
     */
    fun complete(context: Context, first: Step) {
        val restricted = restricted(context)
        val exempt = exempt(context)
        if (first == Step.QUESTION && exempt && restricted) openSettings(context)
        if (first == Step.PAGE && !exempt && !restricted) request(context)
    }

    /** Opens the system page where background use of the app is allowed. */
    fun openSettings(context: Context) = open(context, pages(context))

    private fun open(context: Context, choices: List<Intent>) {
        choices.any { runCatching { context.startActivity(it) }.isSuccess }
    }

    private fun pages(context: Context): List<Intent> =
        listOf(ACTION_APP_BATTERY, Settings.ACTION_APPLICATION_DETAILS_SETTINGS).map { Intent(it, app(context)) }

    private fun app(context: Context): Uri = Uri.parse("package:" + context.packageName)

    /** Whether the listener was told about a restriction before, in this or an earlier run of the app. */
    fun asked(context: Context): Boolean = preferences(context).getBoolean(KEY_ASKED, false)

    /** Remembers that the listener was told about a restriction. */
    fun markAsked(context: Context) = preferences(context).edit().putBoolean(KEY_ASKED, true).apply()

    /**
     * Posts the notification that names the restriction; a tap opens the system page. It makes no
     * sound, and is left out once the listener removed it [MAX_DISMISSED] times.
     */
    @SuppressLint("MissingPermission")
    fun notifyRestricted(context: Context) {
        if (preferences(context).getInt(KEY_DISMISSED, 0) >= MAX_DISMISSED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, Lang.t("Background use"), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
            )
        }
        val pages = pages(context)
        val page = pages.firstOrNull { it.resolveActivity(context.packageManager) != null } ?: pages.last()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val title = Lang.t("Background use is restricted")
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_new_release)
            .setContentTitle(title)
            .setContentText(message(context).takeIf { it != title })
            .setContentIntent(PendingIntent.getActivity(context, 0, page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags))
            .setDeleteIntent(PendingIntent.getBroadcast(context, 0, Intent(context, Dismissed::class.java), flags))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        // Without the notification permission nothing is shown; the app names the restriction when it is opened.
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }

    /** Removes the notification, which belongs to the time the app is hidden. */
    fun cancelNotification(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    /** The restriction was lifted: a later one is named again. */
    fun lifted(context: Context) {
        cancelNotification(context)
        val saved = preferences(context)
        if (saved.contains(KEY_DISMISSED)) saved.edit().remove(KEY_DISMISSED).apply()
    }

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** Counts how often the listener removed the notification without opening it. */
    class Dismissed : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val saved = preferences(context)
            saved.edit().putInt(KEY_DISMISSED, saved.getInt(KEY_DISMISSED, 0) + 1).apply()
        }
    }
}

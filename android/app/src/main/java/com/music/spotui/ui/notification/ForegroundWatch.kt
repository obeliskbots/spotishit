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

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSessionService
import com.music.spotui.R
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.di.SongPlayer
import com.music.spotui.power.BackgroundUse
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.components.InWindowSheets
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import java.lang.ref.WeakReference

/**
 * Checks that the playback service keeps its foreground state while music plays on this phone.
 *
 * Android stops a process without that state about ten seconds after its last screen is gone, and
 * the music stops with it until the app is opened. With the display off over the open app the
 * process stays, but Android 17 refuses audio focus to an app without the state, so the next song
 * does not start. The state can go without an error or a call to
 * the service: when background use of the app is restricted (see [BackgroundUse]), Android takes it
 * as soon as the app leaves the screen. The media library asks for the state only when the song or
 * the play state changes, so it also stays away after the setting was changed back.
 *
 * This class looks shortly after the main screen was hidden and after it was shown again, and asks
 * for a missing state again. When the restriction is the reason, the listener is told: by a
 * notification while the app is hidden, and by a message once it is open. All functions are called
 * on the main thread.
 */
@OptIn(UnstableApi::class)
object ForegroundWatch {
    private const val TAG = "SpotishitForeground"

    /** Time for Android to settle the state of the app after a screen was hidden or shown. */
    private const val SETTLE_MS = 1_500L

    /** Display time of the message; it carries a button. */
    private const val NOTICE_MS = 7_000L

    /** The operation behind the restriction of background use, as the system names it. */
    private const val RESTRICTED_OPERATION = "android:run_any_in_background"

    private val main = Handler(Looper.getMainLooper())
    private var service = WeakReference<MediaSessionService>(null)

    /** The main screen while it is shown. */
    private var screen = WeakReference<Activity>(null)

    /** The listener has to be told about the restriction. */
    private var untold = false

    /** The listener was told since the setting was last seen allowed. */
    private var told = false

    /** The notification was posted since the app was hidden. */
    private var notified = false

    /** The first song of this process was looked at. */
    private var firstSongSeen = false

    private var watchingSetting = false

    /** Time in which a media button has started music, with the pause in which repeated presses are counted. */
    private const val KEY_MS = 1_000L

    /** The notification of a start that led to no music. The library's own has another number. */
    private const val KEY_NOTIFICATION = 0x4B15

    /** Asks the media library for the notification and the foreground state; replaced in tests. */
    internal var ask: (MediaSessionService) -> Unit = { it.triggerNotificationUpdate() }

    private val hidden = Runnable { lostWhileHidden() }
    private val shown = Runnable { checkShown() }
    private val sheetClosed = Runnable { if (!InWindowSheets.isOpen) tell() }
    private val settingChanged = AppOpsManager.OnOpChangedListener { _, _ -> main.post { checkSetting() } }

    /** Starts watching [service], which has just been created. */
    fun attach(service: MediaSessionService) {
        this.service = WeakReference(service)
        service.setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                Log.w(TAG, "Android refused the foreground service: ${conditions(service)}")
            }
        })
    }

    /** Ends the watch when [service] is destroyed. */
    fun detach(service: MediaSessionService) {
        if (this.service.get() !== service) return
        watchSetting(service, false)
        BackgroundUse.cancelNotification(service)
        service.clearListener()
        this.service.clear()
    }

    /**
     * Called when Android started [service] for a media button, which happens when the process had
     * ended. Android then waits a few seconds for the foreground state and otherwise reports that
     * the app is not responding. The media library asks for that state only when music plays, but a
     * headset that is put away sends Pause. The state is taken and given back when no music starts.
     * The check is told that [service] is [PlaybackService], whose type stands in the manifest.
     */
    @SuppressLint("ForegroundServiceType")
    fun startedByKey(service: MediaSessionService) {
        main.postDelayed({
            if (inForeground(service) || SongPlayer.playingOrStarting() || SongPlayer.isBufferingOrLoading()) return@postDelayed
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            runCatching {
                // The library makes its channel with the first notification of a song.
                if (service.getSystemService(NotificationManager::class.java).getNotificationChannel(channel) == null) {
                    val name = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID
                    NotificationUtil.createNotificationChannel(service, channel, name, 0, NotificationUtil.IMPORTANCE_LOW)
                }
                val notification = NotificationCompat.Builder(service, channel)
                    .setSmallIcon(R.drawable.ic_stat_spotishit)
                    .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                    .build()
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
                ServiceCompat.startForeground(service, KEY_NOTIFICATION, notification, type)
                ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }.onFailure { Log.w(TAG, "Start by a media button not answered: ${conditions(service)}", it) }
        }, KEY_MS)
    }

    /** Called from the main activity's onStop. */
    fun screenHidden(activity: Activity) {
        main.removeCallbacks(shown)
        if (activity.isChangingConfigurations) return
        screen.clear()
        main.postDelayed(hidden, SETTLE_MS)
    }

    /** Called from the main activity's onStart. */
    fun screenShown(activity: Activity) {
        screen = WeakReference(activity)
        notified = false
        main.removeCallbacks(hidden)
        main.postDelayed(shown, SETTLE_MS)
    }

    /**
     * Called when playback starts or stops. The first song that plays while the app is open is the
     * moment to name a restriction to someone who was never told about it, such as a listener who
     * set the app up before it asked for background use.
     */
    fun playbackChanged() {
        if (firstSongSeen || screen.get() == null || !SongPlayer.playingOrStarting()) return
        val service = service.get() ?: return
        firstSongSeen = true
        if (!BackgroundUse.restricted(service) || BackgroundUse.asked(service)) return
        untold = true
        tellWhenFree()
    }

    /** Whether music plays or starts on this phone while the playback service lacks the foreground state. */
    private fun missing(): Boolean {
        val service = service.get() ?: return false
        if (RemoteFollow.live || TvCast.active || SpeakerCast.active) return false
        return SongPlayer.playingOrStarting() && !inForeground(service)
    }

    private fun inForeground(service: Service): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return service.foregroundServiceType != ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
        }
        // Older versions tell it only in the list of running services, which names the app's own.
        @Suppress("DEPRECATION")
        val running = service.getSystemService(ActivityManager::class.java)?.getRunningServices(Int.MAX_VALUE) ?: return true
        return running.none { it.service.className == service.javaClass.name && !it.foreground }
    }

    /**
     * Looks for the foreground state while the app is hidden, and asks for it again when it is
     * missing and Android may give it. Returns whether it is missing.
     */
    fun lostWhileHidden(): Boolean {
        val service = service.get() ?: return false
        if (!missing()) return false
        Log.w(TAG, "Music plays without the foreground service: ${conditions(service)}")
        if (!BackgroundUse.restricted(service)) {
            ask(service)
            return true
        }
        untold = true
        watchSetting(service, true)
        if (!notified) {
            notified = true
            BackgroundUse.notifyRestricted(service)
        }
        return true
    }

    private fun checkShown() {
        val service = service.get() ?: return
        BackgroundUse.cancelNotification(service)
        if (missing()) ask(service)
        if (!BackgroundUse.restricted(service)) lifted(service) else if (untold) tellWhenFree()
        playbackChanged()
    }

    /** The listener changed the setting, perhaps without coming back to the app. */
    private fun checkSetting() {
        val service = service.get() ?: return
        if (!watchingSetting || BackgroundUse.restricted(service)) return
        lifted(service)
        if (missing()) ask(service)
    }

    private fun lifted(service: MediaSessionService) {
        watchSetting(service, false)
        BackgroundUse.lifted(service)
        untold = false
        told = false
    }

    private fun watchSetting(service: MediaSessionService, on: Boolean) {
        if (watchingSetting == on) return
        val operations = service.getSystemService(AppOpsManager::class.java) ?: return
        watchingSetting = on
        // Where the system does not report this operation, the setting is read when the app is opened.
        runCatching {
            if (on) operations.startWatchingMode(RESTRICTED_OPERATION, service.packageName, settingChanged)
            else operations.stopWatchingMode(settingChanged)
        }
    }

    /** Names the restriction, or waits while the listener is busy in a sheet. */
    private fun tellWhenFree() {
        if (InWindowSheets.isOpen) InWindowSheets.addListener(sheetClosed) else tell()
    }

    private fun tell() {
        InWindowSheets.removeListener(sheetClosed)
        val activity = screen.get() ?: return
        if (!untold || told) return
        untold = false
        told = true
        BackgroundUse.markAsked(activity)
        AppNotice.show(BackgroundUse.message(activity), AppNoticeKind.WARNING, NOTICE_MS, Lang.t("Settings")) {
            BackgroundUse.openSettings(activity)
        }
    }

    /** The settings of Android that decide whether the app may work in the background, for the log. */
    private fun conditions(context: Context): String {
        val saver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
        val bucket = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket
        } else {
            null
        }
        return "restricted=${BackgroundUse.restricted(context)} batteryExempt=${BackgroundUse.exempt(context)}" +
            " batterySaver=$saver bucket=$bucket"
    }
}

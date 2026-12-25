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

import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import android.os.PowerManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.music.spotui.di.SongPlayer
import com.music.spotui.power.BackgroundUse
import com.music.spotui.ui.components.InWindowSheets
import com.music.spotui.update.AppNotice
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Music that plays while the playback service lost its foreground state: the state is asked for
 * again, the main screen stays, and the listener is told when a setting of Android is why.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ForegroundWatchTest {

    class Service : MediaSessionService() {
        override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = null
    }

    private val service = Robolectric.buildService(Service::class.java).create().get()
    private lateinit var screen: Activity
    private var asked = 0
    private val main = shadowOf(Looper.getMainLooper())

    @Before
    fun setUp() {
        screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Messages follow the activity in front, which a test before this one may have set.
        notices("installed", true)
        notices("resumed", WeakReference(screen))
        notices("current", null)
        ForegroundWatch.ask = { asked++ }
        ForegroundWatch.attach(service)
        // As in a process that has played before, for a listener who was told about a restriction.
        BackgroundUse.markAsked(service)
        firstSong(seen = true)
        play(true)
    }

    @After
    fun tearDown() {
        play(false)
        restrict(false)
        while (InWindowSheets.isOpen) InWindowSheets.closed()
        comeBack()
        while (message() != null) Unit
        ForegroundWatch.detach(service)
        ForegroundWatch.ask = { it.triggerNotificationUpdate() }
    }

    @Test
    fun nothingHappensWhileTheServiceIsInTheForeground() {
        foreground(true)
        leave()
        assertFalse(ForegroundWatch.lostWhileHidden())
        comeBack()
        assertEquals(0, asked)
    }

    @Test
    fun aLostStateIsAskedForAgain() {
        leave()
        assertEquals("while hidden", 1, asked)
        comeBack()
        assertEquals("on screen", 2, asked)
        assertNull(message())
    }

    @Test
    fun pausedMusicNeedsNoForegroundState() {
        play(false)
        leave()
        comeBack()
        assertEquals(0, asked)
    }

    /** Android reports an app that does not answer such a start within seconds as not responding. */
    @Test
    fun aMediaButtonThatStartsNoMusicIsAnswered() {
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        notifications.createNotificationChannel(NotificationChannel(channel, "Music", NotificationManager.IMPORTANCE_LOW))
        play(false)
        ForegroundWatch.startedByKey(service)
        main.idleFor(2, TimeUnit.SECONDS)
        // The state can only be given back after it was taken.
        assertTrue("taken and given back", shadowOf(service).isForegroundStopped)
        assertTrue("no notification stays", shadowOf(service).notificationShouldRemoved)
    }

    @Test
    fun aMediaButtonThatStartsMusicLeavesTheStateToTheLibrary() {
        ForegroundWatch.startedByKey(service)
        main.idleFor(2, TimeUnit.SECONDS)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertNull(shadowOf(service).lastForegroundNotification)
    }

    @Test
    fun aRestrictionIsNamedOnce() {
        restrict(true)
        leave()
        assertEquals("Android refuses the state while the app is hidden", 0, asked)
        assertTrue("the main screen stays", ForegroundWatch.lostWhileHidden())
        comeBack()
        assertEquals("it is given while the app is on screen", 1, asked)
        assertEquals("Background use is restricted", message())
        leave()
        comeBack()
        assertNull("the listener knows", message())
        // Allowed, and restricted again later.
        restrict(false)
        leave()
        comeBack()
        restrict(true)
        leave()
        comeBack()
        assertEquals("Background use is restricted", message())
    }

    @Test
    fun theMessageWaitsForAnOpenSheet() {
        restrict(true)
        leave()
        InWindowSheets.opened()
        comeBack()
        assertNull(message())
        InWindowSheets.closed()
        assertEquals("Background use is restricted", message())
    }

    @Test
    fun theNotificationComesWhenTheAppIsLeft() {
        restrict(true)
        leave()
        assertEquals("Background use is restricted", notification()?.title())
        assertNull(notification()?.extras?.getCharSequence(Notification.EXTRA_TEXT))
        comeBack()
        assertNull("the message in the app takes over", notification())
        restrict(false)
        leave()
        assertNull(notification())
    }

    @Test
    fun theNotificationComesWhenTheDisplayGoesOffOverTheApp() {
        restrict(true)
        val power = shadowOf(service.getSystemService(PowerManager::class.java))
        power.turnScreenOn(false)
        leave()
        assertNotNull("the next song would not start", notification())
        power.turnScreenOn(true)
        comeBack()
        assertNull(notification())
    }

    @Test
    fun theNotificationSaysWhatToDoWhenThePageShowsNoRestriction() {
        restrict(true)
        shadowOf(service.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(service.packageName, true)
        leave()
        assertEquals("Turn background use off and on", notification()?.extras?.getCharSequence(Notification.EXTRA_TEXT))
        comeBack()
        assertEquals("Turn background use off and on", message())
    }

    @Test
    fun backgroundUseIsAskedForWithTheStepThatLiftsEverything() {
        assertEquals(BackgroundUse.Step.QUESTION, BackgroundUse.step(restricted = false, exempt = false, sdk = 29))
        assertEquals(BackgroundUse.Step.PAGE, BackgroundUse.step(restricted = true, exempt = false, sdk = 35))
        assertEquals(BackgroundUse.Step.QUESTION, BackgroundUse.step(restricted = true, exempt = false, sdk = 36))
        assertEquals("no question is asked with the exemption", BackgroundUse.Step.PAGE, BackgroundUse.step(restricted = true, exempt = true, sdk = 37))
    }

    @Test
    fun theOtherStepFollowsOnlyWhenTheFirstOneWasAnswered() {
        val power = shadowOf(service.getSystemService(PowerManager::class.java))
        val opened = { shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity?.action }
        val question = android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        val page = "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"
        val app = screen
        while (opened() != null) Unit

        assertEquals(BackgroundUse.Step.QUESTION, BackgroundUse.request(app))
        assertEquals(question, opened())
        BackgroundUse.complete(app, BackgroundUse.Step.QUESTION)
        assertNull("refused", opened())
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        BackgroundUse.complete(app, BackgroundUse.Step.QUESTION)
        assertNull("allowed", opened())
        restrict(true)
        BackgroundUse.complete(app, BackgroundUse.Step.QUESTION)
        assertEquals("the restriction stayed", page, opened())
        BackgroundUse.complete(app, BackgroundUse.Step.PAGE)
        assertNull("nothing was changed on the page", opened())
        restrict(false)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        BackgroundUse.complete(app, BackgroundUse.Step.PAGE)
        assertEquals("the page lifted the restriction only", question, opened())
    }

    @Test
    fun aNotificationRemovedTwiceStaysAway() {
        restrict(true)
        repeat(2) {
            leave()
            assertNotNull(notification())
            dismiss()
            ForegroundWatch.lostWhileHidden()
            assertNull("once for each time the app is left", notification())
            comeBack()
        }
        leave()
        assertNull(notification())
        // A restriction that comes back later is named again.
        comeBack()
        restrict(false)
        leave()
        comeBack()
        restrict(true)
        leave()
        assertNotNull(notification())
    }

    @Test
    fun theFirstSongNamesARestrictionToAListenerWhoWasNeverAsked() {
        service.getSharedPreferences("spotishit_background_use", 0).edit().clear().commit()
        firstSong(seen = false)
        play(false)
        comeBack()
        restrict(true)
        ForegroundWatch.playbackChanged()
        assertNull("nothing plays yet", message())
        play(true)
        ForegroundWatch.playbackChanged()
        assertEquals("Background use is restricted", message())
        firstSong(seen = false)
        ForegroundWatch.playbackChanged()
        assertNull("asked once", message())
    }

    @Test
    fun nobodyIsAskedWithoutARestriction() {
        service.getSharedPreferences("spotishit_background_use", 0).edit().clear().commit()
        firstSong(seen = false)
        comeBack()
        ForegroundWatch.playbackChanged()
        assertNull(message())
    }

    private fun leave() {
        ForegroundWatch.screenHidden(screen)
        settle()
    }

    private fun comeBack() {
        ForegroundWatch.screenShown(screen)
        settle()
    }

    private fun settle() = main.idleFor(2, TimeUnit.SECONDS)

    private fun notices(field: String, value: Any?) =
        AppNotice::class.java.getDeclaredField(field).apply { isAccessible = true }.set(AppNotice, value)

    /** The message on screen, which is then removed. */
    private fun message(): String? {
        main.idle()
        val current = AppNotice::class.java.getDeclaredField("current").apply { isAccessible = true }
        val item = current.get(AppNotice) as? AppNotice.Item ?: return null
        AppNotice.dismiss(item.id)
        settle()
        return item.text
    }

    private val notifications get() = service.getSystemService(NotificationManager::class.java)

    private fun notification(): Notification? = notifications.activeNotifications.firstOrNull()?.notification

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)

    /** The listener swipes the notification away. */
    private fun dismiss() {
        notifications.cancelAll()
        BackgroundUse.Dismissed().onReceive(service, Intent())
    }

    private fun firstSong(seen: Boolean) =
        ForegroundWatch::class.java.getDeclaredField("firstSongSeen").apply { isAccessible = true }.setBoolean(null, seen)

    private fun foreground(on: Boolean) {
        val notification = Notification.Builder(service, "music").setSmallIcon(android.R.drawable.ic_media_play).build()
        if (on) service.startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun restrict(on: Boolean) =
        shadowOf(service.getSystemService(ActivityManager::class.java)).setBackgroundRestricted(on)

    private fun play(on: Boolean) =
        SongPlayer::class.java.getDeclaredField("awaitingStart").apply { isAccessible = true }.setBoolean(null, on)
}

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

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.session.legacy.MediaDescriptionCompat
import androidx.media3.session.legacy.MediaSessionCompat
import androidx.media3.session.legacy.PlaybackStateCompat
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowSystemClock

/** Android hears of the session's state and queue once per change, and a car over Bluetooth as often as before. */
@Config(sdk = [34], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class SessionAnnouncementsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val session = MediaSessionCompat(context, "test", null, null, null)
    private val heard = mutableListOf<PlaybackStateCompat>()

    @Before
    fun listen() {
        SessionAnnouncements.positionsAreReadOut = false
        session.controller.registerCallback(object : androidx.media3.session.legacy.MediaControllerCompat.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
                state?.let(heard::add)
            }
        }, android.os.Handler(Looper.getMainLooper()))
    }

    @After
    fun release() {
        SessionAnnouncements.unwatch()
        session.release()
    }

    private fun announce(
        state: Int = PlaybackStateCompat.STATE_PLAYING,
        position: Long = 10_000L,
        at: Long = 1_000L,
        speed: Float = if (state == PlaybackStateCompat.STATE_PLAYING) 1f else 0f,
        buffered: Long = 60_000L,
        song: String = "song",
        liked: Boolean = false,
    ): Boolean {
        val before = heard.size
        SessionAnnouncements.state(
            session,
            PlaybackStateCompat.Builder()
                .setState(state, position, speed, at)
                .setActions(PlaybackStateCompat.ACTION_PAUSE)
                .setBufferedPosition(buffered)
                .setExtras(Bundle().apply { putString("id", song); putBundle("more", Bundle().apply { putFloat("speed", 1f) }) })
                .addCustomAction(PlaybackStateCompat.CustomAction.Builder("like", if (liked) "Liked" else "Like", if (liked) 2 else 1).build())
                .build(),
        )
        shadowOf(Looper.getMainLooper()).idle()
        return heard.size > before
    }

    @Test
    fun aPositionThatMovedWithTheTimeIsNoNews() {
        assertTrue(announce(position = 10_000L, at = 1_000L))
        assertFalse(announce(position = 13_000L, at = 4_000L))
        assertFalse("the loaded part grows by itself", announce(position = 16_010L, at = 7_000L, buffered = 90_000L))
        assertFalse(announce(position = 3_610_000L, at = 3_601_000L))
    }

    @Test
    fun aPositionThatMovedOtherwiseIsAnnounced() {
        announce(position = 10_000L, at = 1_000L)
        assertTrue("sound that stood still for a moment", announce(position = 12_900L, at = 4_000L))
        assertFalse(announce(position = 15_900L, at = 7_000L))
        assertTrue("a seek back", announce(position = 0L, at = 7_010L))
    }

    @Test
    fun theSpeedCounts() {
        announce(position = 10_000L, at = 1_000L, speed = 1.5f)
        assertFalse(announce(position = 14_500L, at = 4_000L, speed = 1.5f))
        assertTrue(announce(position = 14_500L, at = 4_000L, speed = 1f))
    }

    @Test
    fun everyOtherChangeIsAnnounced() {
        announce()
        assertTrue(announce(state = PlaybackStateCompat.STATE_PAUSED))
        assertFalse(announce(state = PlaybackStateCompat.STATE_PAUSED, at = 900_000L))
        assertTrue(announce(state = PlaybackStateCompat.STATE_BUFFERING))
        assertTrue(announce())
        assertTrue(announce(song = "next"))
        assertTrue(announce(song = "next", liked = true))
        assertFalse(announce(song = "next", liked = true))
    }

    @Test
    fun aDeviceThatReadsThePositionOutHearsItAsOftenAsBefore() {
        SessionAnnouncements.positionsAreReadOut = true
        announce(position = 10_000L, at = 1_000L)
        assertFalse("the same change", announce(position = 10_100L, at = 1_100L))
        assertTrue(announce(position = 13_000L, at = 4_000L))
        assertTrue(announce(position = 16_000L, at = 7_000L))
    }

    @Test
    fun aDeviceThatIsConnectedHearsThePositionAtOnce() {
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        val car = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        audio.setOutputDevices(listOf(speaker))
        SessionAnnouncements.watch(context)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(SessionAnnouncements.positionsAreReadOut)

        announce(position = 10_000L, at = SystemClock.elapsedRealtime())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        val before = heard.size
        audio.addOutputDevice(car, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(SessionAnnouncements.positionsAreReadOut)
        assertEquals(before + 1, heard.size)
        assertEquals(70_000L, heard.last().position)
        assertEquals("the rest is as it was", "song", heard.last().extras?.getString("id"))

        audio.removeOutputDevice(car, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(SessionAnnouncements.positionsAreReadOut)
        SessionAnnouncements.carChanged(true)
        assertTrue("a car that shows the app itself", SessionAnnouncements.positionsAreReadOut)
    }

    @Test
    fun anotherSessionBeginsAnew() {
        announce()
        val other = MediaSessionCompat(context, "other", null, null, null)
        val state = PlaybackStateCompat.Builder().setState(PlaybackStateCompat.STATE_PAUSED, 0L, 0f, 1L).build()
        SessionAnnouncements.state(other, state)
        assertTrue("the first session is told again", announce())
        other.release()
    }

    @Test
    fun theQueueIsAnnouncedOnce() {
        fun queue(vararg titles: String) = titles.mapIndexed { row, title ->
            MediaSessionCompat.QueueItem(MediaDescriptionCompat.Builder().setMediaId(title).setTitle(title).build(), row.toLong())
        }

        fun announced(queue: List<MediaSessionCompat.QueueItem>?) = SessionAnnouncements.isNewQueue(session, queue)
        assertTrue(announced(queue("a", "b")))
        assertFalse(announced(queue("a", "b")))
        assertTrue(announced(queue("b", "a")))
        assertTrue(announced(queue("b")))
        assertTrue(announced(null))
        assertFalse(announced(null))
    }

    @Test
    fun onlyOutputsWithoutADisplayAreMute() {
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        fun output(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        audio.setOutputDevices(listOf(output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertTrue(SessionAnnouncements.onlyMuteOutputs(context))
        for (type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, 99)) {
            audio.setOutputDevices(listOf(output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), output(type)))
            assertEquals("output $type", false, SessionAnnouncements.onlyMuteOutputs(context))
        }
    }
}

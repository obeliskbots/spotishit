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

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The media notification is posted when something in it changes, and whenever it may be missing. */
@OptIn(UnstableApi::class)
@Config(sdk = [34], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class ShownNotificationTest {
    class Playback : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    /** Shows what [show] tells it, as a player that got there by itself. */
    private class Song : SimpleBasePlayer(Looper.getMainLooper()) {
        private var now = State.Builder().build()

        fun show(title: String, state: Int = STATE_READY, playing: Boolean = true, cover: ByteArray? = COVER, commands: Player.Commands = COMMANDS) {
            val details = MediaMetadata.Builder().setTitle(title).setArtist("Artist").setArtworkData(cover, null).build()
            val item = MediaItemData.Builder(title).setMediaItem(MediaItem.Builder().setMediaId(title).build()).setMediaMetadata(details).build()
            now = State.Builder().setAvailableCommands(commands).setPlaylist(listOf(item)).setPlaybackState(state)
                .setPlayWhenReady(playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
            invalidateState()
        }

        override fun getState() = now
    }

    private val service = Robolectric.buildService(Playback::class.java).create().get()
    private val shown = ShownNotification(service)
    private val song = Song()
    private lateinit var session: MediaSession

    @Before
    fun play() {
        song.show("One")
        session = MediaSession.Builder(RuntimeEnvironment.getApplication(), song).setId("shown").build()
        foreground(true)
        assertFalse("the first one is posted", current())
    }

    @After
    fun release() = session.release()

    private fun foreground(on: Boolean) {
        val notification = Notification.Builder(service, "channel").setSmallIcon(android.R.drawable.ic_media_play).build()
        // The type is what Android tells a service about its state; Robolectric keeps the last one given.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) service.startForeground(1, notification, if (on) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        else service.startForeground(1, notification)
    }

    private fun current(foreground: Boolean = true): Boolean {
        shadowOf(Looper.getMainLooper()).idle()
        return shown.isCurrent(session, foreground)
    }

    @Test
    fun anEventWithoutAChangePostsNothing() {
        assertTrue(current())
        song.show("One", state = Player.STATE_BUFFERING)
        assertTrue("the notification does not show that a song loads", current())
        song.show("One", commands = Player.Commands.Builder().addAll(COMMANDS).remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build())
        assertTrue("nor that it cannot be moved in yet", current())
        song.show("One")
        assertTrue(current())
    }

    @Test
    fun everythingThatShowsIsPosted() {
        song.show("Two")
        assertFalse("title", current())
        assertTrue(current())
        song.show("Two", cover = byteArrayOf(9))
        assertFalse("cover", current())
        song.show("Two", cover = null)
        assertFalse("no cover", current())
        song.show("Two", cover = null, playing = false)
        assertFalse("Play instead of Pause", current())
        song.show("Two", cover = null, playing = false, commands = Player.Commands.Builder().addAll(COMMANDS).removeAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build())
        assertFalse("no Next", current())
        val like = CommandButton.Builder(CommandButton.ICON_HEART_UNFILLED).setDisplayName("Like").setPlayerCommand(Player.COMMAND_PLAY_PAUSE).build()
        session.setMediaButtonPreferences(listOf(like))
        assertFalse("another button", current())
        assertTrue(current())
    }

    @Test
    fun aServiceThatLostItsStateAsksForItAgain() {
        foreground(false)
        assertFalse(current())
        assertFalse("not given yet", current())
        foreground(true)
        assertTrue(current())
    }

    @Test
    fun aPausedSongPostsAsBefore() {
        foreground(false)
        song.show("One", playing = false)
        assertFalse(current(foreground = false))
        assertFalse("the notification may have been swiped away", current(foreground = false))
    }

    @Test
    @Config(sdk = [28])
    fun anOlderAndroidDoesNotTellTheStateSoNothingIsLeftOut() {
        assertFalse(current())
        assertFalse(current())
    }

    private companion object {
        val COVER = byteArrayOf(1, 2, 3)
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAllCommands().build()
    }
}

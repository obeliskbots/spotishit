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

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A song that is being started is reported by the media session at once. The foreground service
 * then starts while the app is on screen, also when the song is found after the listener left.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackSessionStartTest {

    @After
    fun tearDown() {
        SongPlayer.onStartChanged = null
        set("awaitingStart", false)
        set("networkRecoveryActive", false)
    }

    @Test
    fun aRequestedSongLoadsWhileThePlayerIsEmpty() {
        assertTrue(sessionShowsStart(true, Player.STATE_IDLE, playerPlayWhenReady = false, holdsEarlierSong = true))
    }

    @Test
    fun aRequestedSongLoadsWhileThePlayerHoldsTheSongBeforeIt() {
        assertTrue(sessionShowsStart(true, Player.STATE_READY, playerPlayWhenReady = false, holdsEarlierSong = true))
        assertTrue(sessionShowsStart(true, Player.STATE_ENDED, playerPlayWhenReady = false, holdsEarlierSong = true))
    }

    @Test
    fun thePlayerIsReportedOnceItHoldsTheSongOrStillPlays() {
        assertFalse(sessionShowsStart(true, Player.STATE_READY, playerPlayWhenReady = false, holdsEarlierSong = false))
        assertFalse(sessionShowsStart(true, Player.STATE_READY, playerPlayWhenReady = true, holdsEarlierSong = true))
        assertFalse(sessionShowsStart(false, Player.STATE_IDLE, playerPlayWhenReady = false, holdsEarlierSong = true))
        assertFalse(sessionShowsStart(false, Player.STATE_READY, playerPlayWhenReady = false, holdsEarlierSong = true))
    }

    @Test
    fun theSongBeingStartedIsTheOnlyItem() {
        val item = MediaItem.Builder().setMediaId("41").build()
        val timeline = startingSongTimeline(item, songId = 41, durationMs = 200_000L)
        assertEquals(1, timeline.windowCount)
        assertEquals(0, timeline.currentIndex)
        val window = timeline.getWindow(0, Timeline.Window())
        assertEquals(item, window.mediaItem)
        assertEquals(200_000L, window.durationMs)
        assertFalse(window.isSeekable)
        assertEquals("a rebuilt timeline is the same one", timeline, startingSongTimeline(item, 41, 200_000L))
        assertEquals(C.TIME_UNSET, startingSongTimeline(item, 41, 0L).getWindow(0, Timeline.Window()).durationMs)
    }

    @Test
    fun theSessionIsToldWhenAStartBeginsAndEnds() {
        var reports = 0
        SongPlayer.onStartChanged = { reports++ }
        call("setAwaitingStart", true)
        assertTrue(SongPlayer.awaitsSong)
        call("setAwaitingStart", true)
        assertEquals("an unchanged state is not reported", 1, reports)
        // A failed start that waits for the connection still holds the song.
        call("setNetworkRecoveryActive", true)
        call("setAwaitingStart", false)
        assertTrue(SongPlayer.awaitsSong)
        call("setNetworkRecoveryActive", false)
        assertFalse(SongPlayer.awaitsSong)
        assertEquals(4, reports)
    }

    private fun set(name: String, value: Boolean) =
        SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }.setBoolean(null, value)

    private fun call(name: String, value: Boolean) {
        SongPlayer::class.java.getDeclaredMethod(name, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(SongPlayer, value)
    }
}

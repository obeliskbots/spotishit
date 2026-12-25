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
package com.music.spotui.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where the play button of an episode's page starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeViewModelTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val id = "0ffffffffffffffffffff1"
    private val episode = SongsModel(
        id = "episode:$id".hashCode() and 0x7fffffff, title = "Episode", album = "Show", singer = "Show", coverUri = "",
        url = "episode:$id", durationMs = 3_600_000,
    )
    private val state = CurrentSongState()
    private val model = EpisodeViewModel(state)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.currentRequest = ""
        // Other tests of the same run may leave a player or a song that waits to start.
        playerField("player").set(null, null)
        playerField("listEndCue").set(null, null)
        playerField("holdingFailedTrack").setBoolean(null, false)
        playerField("awaitingStart").setBoolean(null, false)
        SongPlayer.bindState(state)
        EpisodePages.route(episode)
        PodcastProgress.save(context, id, 1_200_000L, 3_600_000L)
    }

    @After
    fun tearDown() {
        SongPlayer.pause()
        SongPlayer.discardRestorePoint(episode.url)
        playerField("awaitingStart").setBoolean(null, false)
        playerField("boundState").set(null, null)
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playerField(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** The position the started episode is to begin at, or 0 when it goes on where the listener stopped. */
    private fun start() = SongPlayer.takeRestorePositionFor(episode.url)

    @Test
    fun aLinkWithATimeStartsThere() {
        model.load(context, id, startMs = 754_000L)
        assertEquals("nothing plays before the button is tapped", "", SongPlayer.currentRequest)
        model.play(context)
        assertEquals(episode.url, SongPlayer.currentRequest)
        assertEquals(754_000L, start())
    }

    @Test
    fun aLinkWithATimeMovesTheEpisodeThatIsPausedAlready() {
        state.replaceQueueByUser(listOf(episode))
        state.updateSongState("", episode.title, episode.singer, false, episode.id, 0, episode.album)
        model.load(context, id, startMs = 754_000L)
        model.play(context)
        assertEquals(754_000L, start())
    }

    @Test
    fun aPageWithoutATimeGoesOnWhereTheListenerStopped() {
        model.load(context, id)
        model.play(context)
        assertEquals(episode.url, SongPlayer.currentRequest)
        assertEquals(0L, start())
    }

    /** A chapter or a line chosen on the page is newer than the time of the link. */
    @Test
    fun aChosenMomentReplacesTheTimeOfTheLink() {
        model.load(context, id, startMs = 754_000L)
        model.play(context, fromMs = 90_000L)
        assertEquals(90_000L, start())
    }
}

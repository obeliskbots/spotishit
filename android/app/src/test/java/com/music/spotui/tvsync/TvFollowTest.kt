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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The phone shows what the TV plays, also when the TV moves to an episode or a song of an extension. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvFollowTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val first = song(1, "1111111111111111111111")
    private val episode = song(2, "", "episode:2222222222222222222222")
    private val extension = song(3, "", "server:org.example.music/3")
    private val last = song(4, "4444444444444444444444")
    private val state = CurrentSongState()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.bindState(state)
        set("target", PairedTv("pair", "tv", "TV", "127.0.0.1", 1, "key", 0L))
    }

    @After
    fun tearDown() {
        set("target", null)
        set("last", null)
        TvCast::class.java.getDeclaredField("needQueue").apply { isAccessible = true }.setBoolean(TvCast, false)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.appCtx = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun song(id: Int, trackId: String, url: String = "https://open.spotify.com/track/$trackId") =
        SongsModel(id = id, title = "Title $id", album = "", singer = "Artist $id", coverUri = "", url = url, spotifyTrackId = trackId)

    private fun set(name: String, value: Any?) =
        TvCast::class.java.getDeclaredField(name).apply { isAccessible = true }.set(TvCast, value)

    private fun show(queue: List<SongsModel>, row: Int) {
        state.replaceQueueByUser(queue)
        val song = queue[row]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, row, song.album)
    }

    /** The TV reports [song], as [TvRemote.state] writes it, with its queue when the phone asked for it. */
    private fun tvPlays(song: SongsModel, queue: List<SongsModel> = emptyList(), row: Int = -1) {
        val report = TvRemoteState(title = song.title, artist = song.singer, spotifyTrackId = song.spotifyTrackId, playing = true)
        TvCast::class.java.getDeclaredMethod("mirror", TvRemoteState::class.java, List::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(TvCast, report, queue, row)
    }

    @Test
    fun thePhoneFollowsToAnEpisodeAndToASongOfAnExtension() {
        show(listOf(first, episode, extension, last), 0)
        tvPlays(episode)
        assertEquals(episode.id, state.songId.value)
        assertEquals(1, state.songIndex.value)
        tvPlays(extension)
        assertEquals(extension.id, state.songId.value)
        tvPlays(last)
        assertEquals(last.id, state.songId.value)
    }

    @Test
    fun anEpisodeTheQueueDoesNotHoldBringsTheTvsQueue() {
        show(listOf(first, last), 0)
        tvPlays(episode)
        assertEquals(first.id, state.songId.value)
        tvPlays(episode, listOf(last, episode), 1)
        assertEquals(episode.id, state.songId.value)
        assertEquals(listOf(last.id, episode.id), state.queue.value.map { it.id })
    }

    @Test
    fun aSongThatIsInTheQueueTwiceIsFollowedForward() {
        show(listOf(first, episode, first, last), 1)
        tvPlays(first)
        assertEquals(2, state.songIndex.value)
        tvPlays(first)
        assertEquals("a report of the same song changes nothing", 2, state.songIndex.value)
    }

    @Test
    fun aTvWithoutAPlayerChangesNothing() {
        show(listOf(first, episode), 1)
        tvPlays(SongsModel())
        assertEquals(1, state.songIndex.value)
    }

    @Test
    fun theTvNamesTheRowItPlays() {
        show(listOf(first, last, first, episode), 2)
        val report = TvRemote.state(context, full = true)
        assertEquals(2, report.getInt("queueIndex"))
        assertEquals(4, report.getJSONArray("queue").length())
    }
}

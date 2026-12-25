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

package com.music.spotui.connect

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.util.LruCache
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Review M49: picks from another device are admitted on the main thread in the order they
 * arrived. A pick of a queued track that still waits there when a newer pick arrives is dropped,
 * so it never starts its track, and the newer pick plays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectPickOrderTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val idA = "0aaaaaaaaaaaaaaaaaaaaa"
    private val idB = "0bbbbbbbbbbbbbbbbbbbbb"
    private val idC = "0ccccccccccccccccccccc"

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.currentRequest = ""
    }

    @After
    fun tearDown() {
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        val point = SongPlayer::class.java.getDeclaredField("restorePoint").apply { isAccessible = true }
            .get(null) as com.music.spotui.di.RestorePoint
        point.clearStart()
        point.query = null
        point.positionMs = 0L
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * Play B (queued) and then Play C (not queued) arrive while the main thread is busy. B is
     * dropped when it reaches the main thread, and C, once resolved, becomes the playing list.
     */
    @Test
    fun olderQueuedPickDoesNotCancelANewerResolvedPick() {
        val a = song(1, idA)
        val b = song(2, idB)
        val c = song(3, idC)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 0, a.album)
        SongPlayer.bindState(state)
        val bridge = ConnectPlayerBridge(context)
        // C resolves from the bridge's own cache, without a network request.
        @Suppress("UNCHECKED_CAST")
        val cache = ConnectPlayerBridge::class.java.getDeclaredField("songCache")
            .apply { isAccessible = true }.get(bridge) as LruCache<String, SongsModel>
        cache.put(idC, c)

        // The main thread is busy: both picks wait there.
        bridge.playWithContext(null, "spotify:track:$idB", 0, 0L, false)
        bridge.playWithContext(null, "spotify:track:$idC", 0, 0L, false)

        // Both admissions run while C cannot resolve yet (the resolver waits for the cache). B,
        // the older pick, starts nothing.
        synchronized(cache) {
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(a.id, state.songId.value)
            assertNotEquals(b.url, SongPlayer.currentRequest)
        }

        val until = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < until && state.queue.value != listOf(c)) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(listOf(c), state.queue.value)
        assertEquals(c.id, state.songId.value)
        assertEquals(c.url, SongPlayer.currentRequest)
    }

    /**
     * Astra review M39: a paused pick of another queued song at 90 s loads it at 90 s without
     * playing it, and a pick at 0 starts at the beginning even when an earlier position is
     * stored for that song.
     */
    @Test
    fun pickOfAnotherSongCarriesItsPositionAndPausedState() {
        val a = song(1, idA)
        val b = song(2, idB)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 0, a.album)
        SongPlayer.bindState(state)
        val bridge = ConnectPlayerBridge(context)

        bridge.playWithContext(null, "spotify:track:$idB", 0, 90_000L, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(b.url, SongPlayer.currentRequest)
        assertEquals(b.id, state.songId.value)
        val paused = SongPlayer::class.java.getDeclaredField("userPausedRequestToken").apply { isAccessible = true }
            .getLong(null)
        val token = SongPlayer::class.java.getDeclaredField("currentRequestToken").apply { isAccessible = true }
            .getLong(null)
        assertEquals(token, paused)
        assertEquals(90_000L, SongPlayer.takeRestorePositionFor(b.url))

        SongPlayer.setRestorePoint(a.url, 60_000L)
        bridge.playWithContext(null, "spotify:track:$idA", 0, 0L, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(a.url, SongPlayer.currentRequest)
        assertEquals(0L, SongPlayer.takeRestorePositionFor(a.url))
    }

    /**
     * Astra review M50: before the player session is restored and bound (a start in the
     * background), a pick from another device is refused, so that device is told, and nothing
     * starts.
     */
    @Test
    fun pickBeforeThePlayerSessionIsBoundIsRefused() {
        val bridge = ConnectPlayerBridge(context)

        val result = bridge.playWithContext(null, "spotify:track:$idA", 0, 0L, false)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(result.isSuccess)
        assertEquals("", SongPlayer.currentRequest)
    }

    /**
     * Astra review M56: a browser pick of another list records its choice on arrival and then
     * loads. A transfer of the current song at 90 s that is admitted meanwhile is the newer
     * choice, so the browser pick fails its check when it completes, and A stays selected with
     * its list.
     */
    @Test
    fun transferOfTheCurrentSongWinsOverAnEarlierBrowserPickStillLoading() {
        val a = song(1, idA)
        val b = song(2, idB)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 0, a.album)
        SongPlayer.bindState(state)
        val bridge = ConnectPlayerBridge(context)
        // What PlaybackService.onSetMediaItems records when the browser pick arrives.
        val browserChoice = state.noteUserChoice()

        bridge.transferPlayback(null, "spotify:track:$idA", 90_000L, false)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("the browser pick no longer applies", state.isLatestPendingChoice(browserChoice))
        assertEquals(a.id, state.songId.value)
        assertEquals(listOf(a, b), state.queue.value)
    }

    /**
     * Astra review M60: a pick accepted while the playback service was bound is dropped when that
     * service ends before the pick reaches the main thread, also when a new service has bound
     * the same state again by then. Nothing is selected and no start is requested.
     */
    @Test
    fun pickIsDroppedWhenTheServiceEndsBeforeItIsAdmitted() {
        val a = song(1, idA)
        val b = song(2, idB)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 0, a.album)
        SongPlayer.bindState(state)
        val bridge = ConnectPlayerBridge(context)

        assertTrue(bridge.playWithContext(null, "spotify:track:$idB", 0, 0L, false).isSuccess)
        // The service is destroyed, and the next one binds before main reaches the pick.
        SongPlayer.unbindState(state)
        assertFalse(bridge.playWithContext(null, "spotify:track:$idB", 0, 0L, false).isSuccess)
        SongPlayer.bindState(state)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(a.id, state.songId.value)
        assertNotEquals(b.url, SongPlayer.currentRequest)
    }

    /**
     * Astra review M60: the service ends while a pick of a song outside the queue is resolved,
     * and the next service binds before it completes. The resolved song neither replaces the
     * saved list nor starts.
     */
    @Test
    fun resolvedPickIsDroppedWhenTheServiceEndedWhileItResolved() {
        val a = song(1, idA)
        val b = song(2, idB)
        val c = song(3, idC)
        val state = CurrentSongState()
        state.replaceQueueByUser(listOf(a, b))
        state.updateSongState(a.coverUri, a.title, a.singer, false, a.id, 0, a.album)
        SongPlayer.bindState(state)
        val bridge = ConnectPlayerBridge(context)
        @Suppress("UNCHECKED_CAST")
        val cache = ConnectPlayerBridge::class.java.getDeclaredField("songCache")
            .apply { isAccessible = true }.get(bridge) as LruCache<String, SongsModel>
        cache.put(idC, c)

        bridge.playWithContext(null, "spotify:track:$idC", 0, 0L, false)
        synchronized(cache) {
            // Admitted; the resolver waits for the cache. The service ends and a new one binds
            // the same state before the song is resolved.
            shadowOf(Looper.getMainLooper()).idle()
            SongPlayer.unbindState(state)
            SongPlayer.bindState(state)
        }
        val until = System.currentTimeMillis() + 1_500L
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(listOf(a, b), state.queue.value)
        assertEquals(a.id, state.songId.value)
        assertNotEquals(c.url, SongPlayer.currentRequest)
    }

    private fun song(id: Int, trackId: String) = SongsModel(
        id = id,
        title = "Connect song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:$trackId",
        spotifyTrackId = trackId,
        durationMs = 200_000,
    )
}

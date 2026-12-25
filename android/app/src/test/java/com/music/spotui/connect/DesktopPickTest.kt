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
import com.music.spotui.play.ListEnd
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackCommands
import com.music.spotui.stream.Tune
import com.music.spotui.ui.repository.AppRepository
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

/** What the phone's player does with a song or a playlist picked on a desktop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DesktopPickTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val idA = "0aaaaaaaaaaaaaaaaaaaaa"
    private val state = CurrentSongState()
    private val old = song(1, idA)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.currentRequest = ""
        state.replaceQueueByUser(listOf(old))
        state.updateSongState(old.coverUri, old.title, old.singer, false, old.id, 0, old.album)
        SongPlayer.bindState(state)
    }

    @After
    fun tearDown() {
        ListEnd.repository = null as AppRepository?
        // A picked song never gets as far as playing here, and the tests that follow share the player.
        SongPlayer::class.java.getDeclaredField("awaitingStart").apply { isAccessible = true }.setBoolean(null, false)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
        LocalShuffle.adoptRemote("off")
        SongPlayer.appCtx = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** A transfer that names no song must not start the song the phone happened to hold. */
    @Test
    fun aTransferWithoutASongDoesNotStartTheOldSong() {
        val command = com.music.spotui.connect.core.RemoteCommandParser.mapEndpoint(
            "transfer",
            com.music.spotui.connect.protocol.JsonCodec.obj(
                "endpoint" to "transfer",
                // A playback state whose song cannot be read.
                "data" to java.util.Base64.getEncoder().encodeToString(
                    com.music.spotui.connect.protocol.ProtoWriter()
                        .message(2, com.music.spotui.connect.protocol.ProtoWriter().varint(1, 1L).varint(2, 5_000L)).toByteArray(),
                ),
            ),
        )
        val bridge = ConnectPlayerBridge(context)
        val result = command?.let { bridge.transferPlayback(it.targetDeviceId, it.trackUri, it.positionMs, it.boolValue) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotEquals("the old song started", old.url, SongPlayer.currentRequest)
        assertFalse("the desktop is told that nothing started", result?.isSuccess == true)
    }

    /** The phone goes on with the playlist the desktop picked the song in, not with its old queue. */
    @Test
    fun aSongPickedInAPlaylistPlaysOnInThatPlaylist() {
        val lists = Lists(listOf(b, c, d))
        val bridge = bridge(lists, c)
        assertTrue(bridge.playPick(pick(c, 1)).isSuccess)
        await { state.queue.value.size == 3 }
        assertEquals(c.url, SongPlayer.currentRequest)
        assertEquals(listOf(b, c, d), state.queue.value)
        assertEquals(1, state.songIndex.value)
        assertEquals(c.id, state.songId.value)
        assertEquals("spotify:playlist:$playlist", lists.asked.single())
        assertEquals(playlist, state.spotifyPlaybackContext.value?.id)
    }

    /** The same when the phone's old queue happens to hold the picked song. */
    @Test
    fun aPickOfASongTheOldQueueHoldsDoesNotGoOnInTheOldQueue() {
        state.replaceQueueByUser(listOf(old, c, e))
        val bridge = bridge(Lists(listOf(b, c, d)))
        bridge.playPick(pick(c, 1))
        await { d in state.queue.value }
        assertEquals(c.url, SongPlayer.currentRequest)
        assertEquals(listOf(b, c, d), state.queue.value)
        assertEquals(1, state.songIndex.value)
    }

    /** The queue arrives around the song that plays; the song is not started again. */
    @Test
    fun theListIsPutAroundTheSongWithoutStartingItAgain() {
        val lists = Lists(listOf(b, c), listOf(b, c, d))
        val bridge = bridge(lists, c)
        lists.gate = java.util.concurrent.CountDownLatch(1)
        bridge.playPick(pick(c, 1))
        await { SongPlayer.currentRequest == c.url }
        val started = startToken()
        lists.gate.countDown()
        await { state.queue.value.size == 3 }
        assertEquals(listOf(b, c, d), state.queue.value)
        assertEquals(started, startToken())
    }

    /** Play on the playlist itself names no song. */
    @Test
    fun aPlaylistStartedWithoutASongPlaysFromItsFirstSong() {
        val bridge = bridge(Lists(listOf(b, c, d)))
        assertTrue(bridge.playPick(pick(null, 0)).isSuccess)
        await { SongPlayer.currentRequest != "" }
        assertEquals(b.url, SongPlayer.currentRequest)
        assertEquals(listOf(b, c, d), state.queue.value)
        assertEquals(0, state.songIndex.value)
    }

    /** A playlist that does not load starts nothing, neither the old song nor another one. */
    @Test
    fun aPlaylistThatDoesNotLoadStartsNothing() {
        val lists = Lists()
        val bridge = bridge(lists)
        bridge.playPick(pick(null, 0))
        await { lists.asked.isNotEmpty() && !state.preparingState.value }
        assertEquals("", SongPlayer.currentRequest)
        assertEquals(listOf(old), state.queue.value)
        assertFalse(state.preparingState.value)
    }

    /** With shuffle on, the picked song comes first and every other song of the list follows. */
    @Test
    fun aPickWithShuffleKeepsTheSongFirstAndQueuesTheWholeList() {
        val bridge = bridge(Lists(listOf(b, c, d, e)), d)
        bridge.playPick(pick(d, 2).copy(shuffle = true))
        await { state.queue.value.size == 4 }
        assertEquals(d, state.queue.value.first())
        assertEquals(setOf(b, c, d, e), state.queue.value.toSet())
        assertTrue(LocalShuffle.enabled())
    }

    /** A list that finishes loading after a newer pick is not put into the newer pick's queue. */
    @Test
    fun aListThatLoadsAfterANewerPickIsDropped() {
        val lists = Lists(listOf(b, c, d))
        val bridge = bridge(lists, c, e)
        lists.gate = java.util.concurrent.CountDownLatch(1)
        bridge.playPick(pick(c, 1))
        await { SongPlayer.currentRequest == c.url }
        bridge.playWithContext(null, "spotify:track:${e.spotifyTrackId}", 0, 0L, false)
        await { SongPlayer.currentRequest == e.url }
        lists.gate.countDown()
        settle()
        assertEquals(listOf(e), state.queue.value)
        assertEquals(e.url, SongPlayer.currentRequest)
    }

    /** Shuffle switched on or off on the desktop changes the phone's shuffle, not only its answer. */
    @Test
    fun shuffleFromTheDesktopIsApplied() {
        val bridge = bridge(Lists())
        bridge.setShuffle(true)
        settle()
        assertTrue(LocalShuffle.enabled())
        bridge.setShuffle(false)
        settle()
        assertFalse(LocalShuffle.enabled())
    }

    /** A song that is in the queue twice: Next means the row after the current one. */
    @Test
    fun aSkipToASongQueuedTwiceTakesTheNextOne() {
        state.replaceQueueByUser(listOf(b, old, b, c))
        state.updateSongState(old.coverUri, old.title, old.singer, false, old.id, 1, old.album)
        bridge(Lists()).executeRemoteCommand(ConnectCommand(ConnectCommandType.SKIP_NEXT, trackUri = b.url, spotifyTrackId = b.spotifyTrackId))
        settle()
        assertEquals(2, state.songIndex.value)
    }

    /**
     * Next and Previous of another device reach the playback service on the main thread, where the
     * player accepts calls, and not as a media key, which Android can give to another app.
     */
    @Test
    fun nextAndPreviousReachTheServiceOnTheMainThread() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun note(what: String) {
            asked += what + if (Looper.myLooper() == Looper.getMainLooper()) "" else " off the main thread"
        }
        val service = java.lang.reflect.Proxy.newProxyInstance(
            PlaybackCommands::class.java.classLoader, arrayOf(PlaybackCommands::class.java),
        ) { _, method, args ->
            note(if (method.name == "skip") "skip ${args[0]}" else method.name)
            null
        } as PlaybackCommands
        Tune.service(service)
        try {
            val bridge = bridge(Lists())
            kotlin.concurrent.thread {
                bridge.executeRemoteCommand(ConnectCommand(ConnectCommandType.SKIP_NEXT))
                bridge.executeRemoteCommand(ConnectCommand(ConnectCommandType.SKIP_PREV))
                bridge.executeRemoteCommand(ConnectCommand(ConnectCommandType.SKIP_PREV, boolValue = true))
            }.join()
            settle()
        } finally {
            Tune.detachService(service)
        }
        assertEquals(listOf("skip true", "skip false", "previousSong"), asked.toList())
    }

    private val playlist = "37i9dQZF1DXcBWIGoYBM5M"
    /** An episode picked in a show plays on in that show. */
    @Test
    fun anEpisodePickedInAShowPlaysOnInThatShow() {
        val lists = Lists(listOf(newer, episode, older))
        val bridge = bridge(lists, episode)
        assertTrue(bridge.playPick(episodePick(754_000L)).isSuccess)
        await { state.queue.value.size == 3 }
        assertEquals(episode.url, SongPlayer.currentRequest)
        assertEquals(listOf(newer, episode, older), state.queue.value)
        assertEquals(1, state.songIndex.value)
        assertEquals("spotify:show:$show", lists.asked.single())
        assertEquals(754_000L, SongPlayer.takeRestorePositionFor(episode.url))
    }

    /** A pick that names no place leaves the episode where it is; one that names a place moves it. */
    @Test
    fun aPickOfTheEpisodeThatIsHereKeepsItsPlace() {
        state.replaceQueueByUser(listOf(newer, episode, older))
        state.updateSongState(episode.coverUri, episode.title, episode.singer, false, episode.id, 1, episode.album)
        SongPlayer.currentRequest = episode.url
        SongPlayer.handOverStart(episode.url, 600_000L)
        val bridge = bridge(Lists(listOf(newer, episode, older)))
        bridge.playPick(episodePick(0L))
        settle()
        assertEquals(listOf(newer, episode, older), state.queue.value)
        assertEquals(episode.id, state.songId.value)
        assertEquals(600_000L, SongPlayer.takeRestorePositionFor(episode.url))
    }

    /** Other devices see a queue of songs and episodes under their own addresses. */
    @Test
    fun theQueueIsReportedWithSongsAndEpisodes() {
        state.replaceQueueByUser(listOf(old, episode, b))
        state.updateSongState(episode.coverUri, episode.title, episode.singer, false, episode.id, 1, episode.album)
        val snapshot = bridge(Lists()).currentSnapshot()
        assertEquals("spotify:episode:$episodeId", snapshot.trackUri)
        assertEquals(episode.url, snapshot.spotifyTrackId)
        assertEquals(listOf(old.url, "spotify:episode:$episodeId", b.url), snapshot.queueUris)
        assertEquals(3_600_000L, snapshot.durationMs)
        assertTrue(snapshot.reportableToExternalSync)
    }

    @Test
    fun skippingToAQueuedEpisodeSelectsIt() {
        state.replaceQueueByUser(listOf(old, b, episode))
        state.updateSongState(old.coverUri, old.title, old.singer, false, old.id, 0, old.album)
        bridge(Lists()).executeRemoteCommand(ConnectCommand(ConnectCommandType.SKIP_NEXT, spotifyTrackId = episode.url))
        settle()
        assertEquals(episode.id, state.songId.value)
        assertEquals(episode.url, SongPlayer.currentRequest)
    }

    private val show = "38bS44xjbVVZ3No3ByF1dJ"
    private val episodeId = "0ffffffffffffffffffff1"
    private val newer = episode("0ffffffffffffffffffff0")
    private val episode = episode(episodeId)
    private val older = episode("0ffffffffffffffffffff2")

    private fun episode(id: String) = SongsModel(
        id = "episode:$id".hashCode() and 0x7fffffff, title = "Episode", album = "Show", singer = "Show", coverUri = "",
        url = "episode:$id", durationMs = 3_600_000,
    )

    private fun episodePick(positionMs: Long) = ConnectCommand(
        ConnectCommandType.PLAY,
        trackUri = "spotify:episode:$episodeId",
        queueIndex = 0,
        positionMs = positionMs,
        contextUri = "spotify:show:$show",
    )

    private val b = song(2, "0bbbbbbbbbbbbbbbbbbbbb")
    private val c = song(3, "0ccccccccccccccccccccc")
    private val d = song(4, "0ddddddddddddddddddddd")
    private val e = song(5, "0eeeeeeeeeeeeeeeeeeeee")

    /** Gives the copies of a playlist one after the other, as the app's catalog does. */
    private inner class Lists(private vararg val copies: List<SongsModel>) : RemoteListSource {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String?>()
        @Volatile var gate = java.util.concurrent.CountDownLatch(0)
        override suspend fun load(contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit) {
            asked += contextUri
            gate.await()
            copies.forEach { onList(RemoteList(it, com.music.spotui.di.SpotifyPlaybackContext.playlist(playlist))) }
        }
    }

    /** A bridge that finds [known] songs without a request. */
    private fun bridge(lists: RemoteListSource, vararg known: SongsModel) = ConnectPlayerBridge(context, lists).also { bridge ->
        @Suppress("UNCHECKED_CAST")
        val cache = ConnectPlayerBridge::class.java.getDeclaredField("songCache").apply { isAccessible = true }
            .get(bridge) as LruCache<String, SongsModel>
        known.forEach { cache.put(it.connectId, it) }
    }

    private fun pick(song: SongsModel?, index: Int) = ConnectCommand(
        ConnectCommandType.PLAY,
        trackUri = song?.url,
        queueIndex = index,
        contextUri = "spotify:playlist:$playlist",
    )

    private fun startToken() = SongPlayer::class.java.getDeclaredField("currentRequestToken").apply { isAccessible = true }.getLong(null)

    private fun await(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < until && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun settle() {
        val until = System.currentTimeMillis() + 300L
        await { System.currentTimeMillis() > until }
    }

    private fun song(id: Int, trackId: String) = SongsModel(
        id = id, title = "Song $id", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:$trackId", spotifyTrackId = trackId, durationMs = 200_000,
    )
}

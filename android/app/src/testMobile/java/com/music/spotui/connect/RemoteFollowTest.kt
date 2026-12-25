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
import android.content.pm.PackageManager
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.connect.core.ClusterPlayer
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.LocalShuffle
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The phone shows and controls what a desktop plays, and its own song never starts because of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteFollowTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val desk = "de5c70b0de5c70b0de5c70b0de5c70b0de5c70b0"
    private val playlist = "37i9dQZF1DXcBWIGoYBM5M"
    private val old = song(1, "0aaaaaaaaaaaaaaaaaaaaa")
    private val b = song(2, "0bbbbbbbbbbbbbbbbbbbbb")
    private val c = song(3, "0ccccccccccccccccccccc")
    private val d = song(4, "0ddddddddddddddddddddd")
    private val all = listOf(old, b, c, d)
    private val state = CurrentSongState()
    private val sent = CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
    private var accepts = true
    private var phoneBusy = false
    private val listsBefore = RemoteFollow.lists
    private val sendBefore = RemoteFollow.send
    private val busyBefore = RemoteFollow.phoneBusy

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
        RemoteFollow.resetForTest()
        RemoteFollow.phoneBusy = { phoneBusy }
        RemoteFollow.send = { device, endpoint, arguments ->
            assertEquals(desk, device)
            sent += endpoint to arguments
            if (accepts) ConnectResult.ok() else ConnectResult.failure("refused")
        }
        RemoteFollow.lists = {
            RemoteListSource { contextUri, tracks, onList ->
                if (contextUri != null) {
                    onList(RemoteList(listOf(b, c, d), SpotifyPlaybackContext.playlist(playlist)))
                } else {
                    onList(RemoteList(tracks.mapNotNull { uri -> all.firstOrNull { it.url == uri } }, null))
                }
            }
        }
    }

    @After
    fun tearDown() {
        (playerField.get(null) as ExoPlayer?)?.release()
        playerField.set(null, null)
        RemoteFollow.resetForTest()
        RemoteFollow.lists = listsBefore
        RemoteFollow.send = sendBefore
        RemoteFollow.phoneBusy = busyBefore
        // A picked song never gets as far as playing here, and the tests that follow share the player.
        SongPlayer::class.java.getDeclaredField("awaitingStart").apply { isAccessible = true }.setBoolean(null, false)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
        LocalShuffle.adoptRemote("off")
        SongPlayer.appCtx = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playback(song: SongsModel, playing: Boolean = true, positionMs: Long = 60_000L, next: List<SongsModel> = emptyList(), shuffle: Boolean = false) =
        RemotePlayback(
            desk, "Desk", "Computer",
            ClusterPlayer(song.url, "spotify:playlist:$playlist", playing, positionMs, System.currentTimeMillis(), 200_000L, shuffle, emptyList(), next.map { it.url }),
        )

    private fun follow(playback: RemotePlayback?, until: () -> Boolean = { false }) {
        RemoteFollow.onRemotePlayback(playback)
        await(if (playback == null) 300L else 3_000L, until)
    }

    private fun await(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun followDesktop() = follow(playback(c, next = listOf(d))) { state.queue.value == listOf(b, c, d) }

    /** The report: a song started on the desktop is shown here with its list, playing, and nothing starts. */
    @Test
    fun theDesktopsSongListAndPlayStateAreShown() {
        followDesktop()
        assertEquals(c.id, state.songId.value)
        assertEquals(listOf(b, c, d), state.queue.value)
        assertEquals(1, state.songIndex.value)
        assertTrue(state.playingState.value)
        assertEquals("Desk", RemoteFollow.activeName.value)
        assertEquals("Desk", ConnectState.output().name)
        assertTrue(SongPlayer.getCurrentPosition() in 60_000L..64_000L)
        assertEquals("nothing started on the phone", "", SongPlayer.currentRequest)

        follow(playback(d)) { state.songId.value == d.id }
        assertEquals(2, state.songIndex.value)
        follow(playback(d, playing = false)) { !state.playingState.value }
        assertFalse(SongPlayer.isPlaying())
        assertTrue("still the desktop's to resume", RemoteFollow.live)
    }

    @Test
    fun aPhoneThatPlaysOrADesktopThatIsPausedChangesNothing() {
        phoneBusy = true
        follow(playback(c, next = listOf(d))) { state.songId.value == c.id }
        assertEquals(old.id, state.songId.value)
        phoneBusy = false
        RemoteFollow.resetForTest()
        RemoteFollow.onRemotePlayback(playback(c, playing = false))
        await(400L) { RemoteFollow.live }
        assertEquals(old.id, state.songId.value)
        assertNull(RemoteFollow.activeName.value)
    }

    /** Controls on the phone go to the desktop; the phone's own player starts nothing. */
    @Test
    fun theControlsReachTheDesktop() {
        followDesktop()
        SongPlayer.pause()
        assertFalse(state.playingState.value)
        SongPlayer.play()
        assertTrue(state.playingState.value)
        SongPlayer.seekTo(90_000L)
        assertTrue(SongPlayer.getCurrentPosition() in 90_000L..92_000L)
        RemoteFollow.forwardSkip(false)
        SongPlayer.playSong(d.url, context)
        await { sent.size == 5 }
        assertEquals(listOf("pause", "resume", "seek_to", "skip_prev", "skip_next"), sent.map { it.first })
        assertEquals(90_000L, sent[2].second["value"])
        assertEquals("", SongPlayer.currentRequest)
    }

    /** A state from before a command does not show the old state again, a refused command does. */
    @Test
    fun aStateFromBeforeACommandIsNotShown() {
        followDesktop()
        SongPlayer.pause()
        follow(playback(c, next = listOf(d))) { false.also { shadowOf(Looper.getMainLooper()).idle() } || sent.size == 1 }
        assertFalse(state.playingState.value)
        follow(playback(c, playing = false, next = listOf(d))) { true }
        accepts = false
        SongPlayer.play()
        assertTrue(state.playingState.value)
        await { !state.playingState.value }
        assertFalse(state.playingState.value)
    }

    /** The desktop is closed: Play on the phone continues its song, not the phone's earlier one. */
    @Test
    fun playAfterTheDesktopIsGoneContinuesTheDesktopsSong() {
        followDesktop()
        follow(null)
        assertFalse(state.playingState.value)
        assertNull(RemoteFollow.activeName.value)
        assertFalse(ConnectState.output().external())
        assertEquals(c.id, state.songId.value)
        assertTrue(SongPlayer.getCurrentPosition() >= 60_000L)
        SongPlayer.play()
        assertEquals(c.url, SongPlayer.currentRequest)
        assertTrue(SongPlayer.takeRestorePositionFor(c.url) >= 60_000L)
        assertFalse(RemoteFollow.active)
    }

    /** A song from another list plays on the phone, as it does without a desktop. */
    @Test
    fun aSongFromAnotherListPlaysHere() {
        followDesktop()
        state.replaceQueueByUser(listOf(old))
        state.updateSongState(old.coverUri, old.title, old.singer, true, old.id, 0, old.album)
        SongPlayer.playSong(old.url, context)
        assertEquals(old.url, SongPlayer.currentRequest)
        assertFalse(RemoteFollow.active)
        assertTrue(sent.isEmpty())
    }

    /**
     * "Play on this phone" chosen on the desktop hands over the very song that is shown here. The
     * phone's own player still holds the song it played before, and that one stays silent.
     */
    @Test
    fun aTransferOfTheShownSongStartsItHere() {
        val exo = ExoPlayer.Builder(context).build()
        exo.setMediaItem(MediaItem.fromUri("file:///earlier-song.mp3"))
        playerField.set(null, exo)
        followDesktop()
        val bridge = ConnectPlayerBridge(context, RemoteListSource { _, _, _ -> })
        assertTrue(bridge.transferPlayback(null, c.url, 70_000L, false).isSuccess)
        await { SongPlayer.currentRequest != "" }
        assertEquals(c.url, SongPlayer.currentRequest)
        assertEquals(70_000L, SongPlayer.takeRestorePositionFor(c.url))
        assertTrue("the desktop gets no command", sent.isEmpty())
    }

    private val playerField = SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }

    /** A pause meant for the phone, sent when the desktop takes over, never reaches the desktop. */
    @Test
    fun aPauseForThePhoneIsNotPassedOnToTheDesktop() {
        followDesktop()
        val bridge = ConnectPlayerBridge(context, RemoteListSource { _, _, _ -> })
        bridge.executeRemoteCommand(ConnectCommand(ConnectCommandType.PAUSE))
        await(300L) { sent.isNotEmpty() }
        assertTrue(sent.isEmpty())
        assertTrue(state.playingState.value)
        assertEquals(ConnectPlaybackState.IDLE, bridge.currentSnapshot().state)
    }

    /** With shuffle on, the desktop's order is shown and not the playlist's. */
    @Test
    fun aShuffledDesktopIsShownInItsOwnOrder() {
        follow(playback(c, next = listOf(b, d), shuffle = true)) { state.queue.value.size == 3 }
        assertEquals(listOf(c, b, d), state.queue.value)
        assertTrue(state.shuffle.value)
    }

    /** In the car, Play belongs to the phone. */
    @Test
    fun withACarTheDesktopIsNotControlled() {
        followDesktop()
        RemoteFollow.setPhoneOnly(true)
        await(300L) { !RemoteFollow.live }
        assertFalse(RemoteFollow.live)
        SongPlayer.play()
        assertEquals(c.url, SongPlayer.currentRequest)
        assertTrue(sent.isEmpty())
    }

    /**
     * A paired TV starts playing. The account then names the TV's own Connect device, which can be
     * shown here before the TV's message arrives. The TV becomes the output and is not paused.
     */
    @Test
    fun aPairedTvThatPlaysIsNotPaused() {
        followDesktop()
        try {
            TvCast.onTvEvent(context, tv, "state", tvState(playing = true))
            await { TvCast.active }
            await(300L) { sent.isNotEmpty() }
            assertTrue(TvCast.active)
            assertFalse(RemoteFollow.active)
            assertTrue("the TV got $sent", sent.isEmpty())
        } finally {
            TvCast.onOutputCleared(false)
        }
    }

    /** "Play on phone" chosen on the TV: the song starts here and is not sent back to the TV. */
    @Test
    fun aSongHandedOverByATvPlaysHere() {
        followDesktop()
        TvCast.onTvEvent(context, tv, "handoff", tvState(playing = true))
        await { SongPlayer.currentRequest != "" || sent.isNotEmpty() }
        assertEquals(c.url, SongPlayer.currentRequest)
        assertTrue("the TV got $sent", sent.isEmpty())
    }

    /** A TV tells its paired phone what it plays, so it never shows another device's playback as its own. */
    @Test
    fun aTelevisionFollowsNothing() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        follow(playback(c, next = listOf(d))) { RemoteFollow.live }
        assertFalse(RemoteFollow.live)
        assertEquals(old.id, state.songId.value)
        assertFalse(SongPlayer.isPlaying())
    }

    private val tv = PairedTv("pair", "tv", "TV", "127.0.0.1", 9, "a2V5", 0L)

    /** A desktop that plays a podcast: the episode is shown, controlled, and its place is kept here. */
    @Test
    fun aDesktopsEpisodeIsShownAndControlled() {
        RemoteFollow.lists = {
            object : RemoteListSource {
                override suspend fun load(contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit) {
                    if (contextUri == null) onList(RemoteList(shown.filter { "spotify:${it.url}" in trackUris }, null))
                }

                override suspend fun loadAround(itemUri: String?, contextUri: String?, trackUris: List<String>, onList: suspend (RemoteList) -> Unit) {
                    assertEquals("spotify:${episode.url}", itemUri)
                    onList(RemoteList(shown, null))
                }
            }
        }
        val player = ClusterPlayer(
            "spotify:${episode.url}", "spotify:show:38bS44xjbVVZ3No3ByF1dJ", true, 754_000L, System.currentTimeMillis(), 3_600_000L,
            next = listOf("spotify:${older.url}"),
        )
        follow(RemotePlayback(desk, "Desk", "Computer", player)) { state.queue.value == shown }
        assertEquals(shown, state.queue.value)
        assertEquals(episode.id, state.songId.value)
        assertTrue(state.playingState.value)
        assertEquals(3_600_000L, SongPlayer.getDuration())
        assertTrue(SongPlayer.getCurrentPosition() in 754_000L..758_000L)
        assertTrue("the 15 second buttons are for the episode", com.music.spotui.podcast.PodcastExtras.episodePlaying())

        assertTrue(SongPlayer.seekTo(769_000L))
        SongPlayer.pause()
        await { sent.size == 2 }
        assertEquals(listOf("seek_to" to mapOf("value" to 769_000L), "pause" to emptyMap<String, Any?>()), sent.toList())

        follow(null) { !RemoteFollow.live }
        val kept = com.music.spotui.podcast.PodcastProgress.entry(context, episode.url.substringAfter(':'))
        assertTrue("$kept", kept!!.positionMs in 769_000L..772_000L)
        // Playing it on this phone goes on from there.
        SongPlayer.play()
        assertEquals(episode.url, SongPlayer.currentRequest)
        assertTrue(SongPlayer.takeRestorePositionFor(episode.url) in 769_000L..772_000L)
    }

    private val episode = episode("0ffffffffffffffffffff1")
    private val older = episode("0ffffffffffffffffffff2")
    private val shown = listOf(episode("0ffffffffffffffffffff0"), episode, older)

    private fun episode(id: String) = SongsModel(
        id = "episode:$id".hashCode() and 0x7fffffff, title = "Episode", album = "Show", singer = "Show", coverUri = "",
        url = "episode:$id", durationMs = 3_600_000,
    )

    private fun tvState(playing: Boolean) = JSONObject()
        .put("spotifyTrackId", c.spotifyTrackId).put("title", c.title).put("playing", playing).put("positionMs", 30_000L)

    private fun song(id: Int, trackId: String) = SongsModel(
        id = id, title = "Song $id", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:$trackId", spotifyTrackId = trackId, durationMs = 200_000,
    )
}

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

package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.SoundFx
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a switch between a song and its video, and a blend with tempo match, leave on the players. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VersionSwitchTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = shadowOf(Looper.getMainLooper())

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        state.updateQueue(listOf(song(1), song(2)))
        state.updateSongState("", "Song 1", "Artist", true, 1, 0, "Album")
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = song(1).url
    }

    @After
    fun tearDown() {
        scope.cancel()
        SongPlayer.onPlayerSwapped = null
        SongPlayer.stop()
        SongPlayer.exoPlayer?.release()
        setPlayer(null)
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        main.idle()
    }

    /**
     * A pause while the video still loads ends the switch. The new player then belongs to the media
     * session, follows audio focus and pauses when headphones are unplugged, as after a whole switch.
     */
    @Test
    fun aPauseDuringTheSwitchLeavesAPlayerThatTheSessionKnows() {
        val old = playing()
        setPlayer(old)
        state.updatePlayingState(true)
        val told = mutableListOf<ExoPlayer>()
        SongPlayer.onPlayerSwapped = { told += it }
        scope.launch { SongPlayer.blendRestart(context, song(1).url, toVideo = true) { it } }
        main.idle()
        assertTrue(SongPlayer.blending)
        SongPlayer.pause()
        main.idle()
        val now = SongPlayer.exoPlayer!!
        assertNotSame(old, now)
        assertSame(now, told.lastOrNull())
        assertTrue("the new player follows audio focus", followsFocus(now))
    }

    /** On a failing connection the video waited for the network, and after 15 seconds the song that still played was stopped. */
    @Test
    fun theSongGoesOnWhenTheConnectionFailsWhileItsVideoStarts() {
        val old = playing()
        setPlayer(old)
        state.updatePlayingState(true)
        var ended: Boolean? = null
        scope.launch { ended = SongPlayer.blendRestart(context, song(1).url, toVideo = true) { it + 60_000L } }
        main.idle()
        field("videoAudioToken").setLong(null, field("currentRequestToken").getLong(null))
        val error = PlaybackException("no answer", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        val handled = SongPlayer::class.java.getDeclaredMethod("handleMusicVideoError", ExoPlayer::class.java, PlaybackException::class.java)
            .apply { isAccessible = true }.invoke(SongPlayer, SongPlayer.exoPlayer, error)
        assertEquals(true, handled)
        songGoesOn(old) { ended }
    }

    @Test
    fun theSongGoesOnWhenItsVideoDoesNotStart() {
        val old = playing()
        setPlayer(old)
        state.updatePlayingState(true)
        var ended: Boolean? = null
        scope.launch { ended = SongPlayer.blendRestart(context, song(1).url, toVideo = true) { it + 60_000L } }
        main.idleFor(Duration.ofSeconds(16))
        songGoesOn(old) { ended }
    }

    /** The song in [old] sounds until the song plays in another player, which takes over at the same moment. */
    private fun songGoesOn(old: ExoPlayer, ended: () -> Boolean?) {
        // Long enough for several tries of the song on the same connection.
        main.idleFor(Duration.ofSeconds(40))
        assertTrue("the song still sounds", SongPlayer.blending)
        // The player of the new start is silent, which the playback service passes on.
        state.updatePlayingState(SongPlayer.isPlaying())
        assertTrue("and is shown as playing", state.playingState.value)
        assertEquals(emptyList<String>(), calls.filter { it.startsWith("${System.identityHashCode(old)} ") })
        val again = playing()
        setPlayer(again)
        main.idleFor(Duration.ofSeconds(3))
        assertFalse(SongPlayer.blending)
        assertEquals("the video does not play", false, ended())
        assertTrue("${System.identityHashCode(old)} release" in calls)
        // The song is moved to the moment of the song, not to that of the video.
        val moved = calls.filter { it.startsWith("${System.identityHashCode(again)} seekTo") }.map { it.substringAfterLast(' ').toLong() }
        assertTrue("moved to $moved", moved.all { it < 30_000L })
    }

    /** The page says what is heard: the song, until its sound ends without another start. */
    @Test
    fun aSwitchThatIsGivenUpShowsThatNothingPlays() {
        val old = playing()
        setPlayer(old)
        state.updatePlayingState(true)
        scope.launch { SongPlayer.blendRestart(context, song(1).url, toVideo = true) { it } }
        main.idle()
        val video = SongPlayer.exoPlayer!!
        val listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
            .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(video) as Player.Listener
        listener.onIsPlayingChanged(false)
        assertTrue("the song still sounds", state.playingState.value)
        SongPlayer::class.java.getDeclaredMethod("releaseBlendHolder", Context::class.java).apply { isAccessible = true }.invoke(SongPlayer, context)
        assertFalse(state.playingState.value)
    }

    /** Another song on a player that is still slowed for tempo match plays at its own speed. */
    @Test
    fun anotherSongEndsTheTempoMatch() {
        val player = ExoPlayer.Builder(context).build()
        SoundFx.tempo(player, 1.06f)
        assertEquals(1.06f, SoundFx.tempoOf(player), 0.0001f)
        SoundFx.prepareTrack(context, player, song(2))
        assertEquals(1f, SoundFx.tempoOf(player), 0.0001f)
        assertEquals(PlaybackParameters.DEFAULT, player.playbackParameters)
        player.release()
    }

    /** Whether [player] was asked to handle audio focus itself, which its playback thread notes. */
    private fun followsFocus(player: ExoPlayer): Boolean {
        fun Any.read(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
        val manager = player.read("internalPlayer")!!.read("audioFocusManager")!!
        val until = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < until && manager.read("audioAttributes") == null) {
            shadowOf(player.playbackLooper).idle()
            Thread.sleep(10)
        }
        return manager.read("audioAttributes") != null
    }

    /** The calls that stop, release or move a player of [playing], each with the player's number before it. */
    private val calls = mutableListOf<String>()

    /** A player that reports a playing song and accepts every other call. */
    private fun playing(): ExoPlayer = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
    ) { self, method, args ->
        if (method.name in setOf("stop", "release", "pause", "seekTo")) {
            calls += "${System.identityHashCode(self)} ${method.name} ${args?.last() ?: ""}".trim()
        }
        when (method.name) {
            "equals" -> self === args[0]
            "hashCode" -> System.identityHashCode(self)
            "toString" -> "playing"
            "getPlayWhenReady", "isPlaying" -> true
            "getPlaybackState" -> Player.STATE_READY
            "getApplicationLooper" -> Looper.getMainLooper()
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getCurrentPosition" -> 10_000L + SystemClock.uptimeMillis() % 1_000L
            "getDuration" -> 200_000L
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
        }
    } as ExoPlayer

    private fun setPlayer(player: ExoPlayer?) = field("player").set(SongPlayer, player)

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun song(id: Int) = SongsModel(
        id = id, title = "Song $id", album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'), durationMs = 200_000,
    )
}

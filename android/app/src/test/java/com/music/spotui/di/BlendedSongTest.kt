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
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.entity.SongsModel
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A song that blends into the next one, with Crossfade or Automix, counts as heard like any other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BlendedSongTest {
    private val ends = song(1, "a")
    private val starts = song(2, "b")
    private val outgoing = player(positionMs = 190_000L)
    private val incoming = player(positionMs = 4_000L)

    private fun song(id: Int, letter: String): SongsModel {
        val trackId = letter.padEnd(22, '0')
        return SongsModel(id, "Song $id", "Album", "Ada", "", "spotify:track:$trackId", trackId, durationMs = 200_000)
    }

    @Before
    fun setUp() {
        SongPlayer.appCtx = RuntimeEnvironment.getApplication()
        SongPlayer.registerSongs(listOf(ends, starts))
        ListeningSignals.clear()
        ListeningSignals.remember(listOf(ends, starts))
        field("player").set(null, outgoing)
        field("secondaryPlayer").set(null, incoming)
        plays(outgoing, ends)
        plays(incoming, starts)
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        field("player").set(null, null)
        field("secondaryPlayer").set(null, null)
        identities().clear()
        SongPlayer.currentRequest = ""
        ListeningSignals.clear()
        SongPlayer.appCtx = null
    }

    @Test
    fun aSongThatBlendsIntoTheNextOneIsReportedAsHeard() {
        SongPlayer.currentRequest = ends.url
        SongPlayer.finalizeCrossfade()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the song that ended, and not the one that began", listOf(1, 0), listOf(ends, starts).map(::finishes))
        assertEquals("the one that began counts as played", listOf(0, 1), listOf(ends, starts).map { track(it).plays })
    }

    /** Without a blend the start of the next song has reported the one before it already. */
    @Test
    fun aSongThatIsFollowedWithoutABlendIsNotReportedTwice() {
        SongPlayer.currentRequest = starts.url
        SongPlayer.finalizeCrossfade()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0, 0), listOf(ends, starts).map(::finishes))
        assertEquals(listOf(0, 0), listOf(ends, starts).map { track(it).plays })
    }

    private fun finishes(song: SongsModel): Int = track(song).completes

    private fun track(song: SongsModel): ListeningSignals.Track {
        val tracks = ListeningSignals::class.java.getDeclaredField("tracks").apply { isAccessible = true }.get(ListeningSignals) as Map<*, *>
        return tracks[song.spotifyTrackId] as ListeningSignals.Track
    }

    private fun plays(player: ExoPlayer, song: SongsModel) {
        identities()[player] = SongPlayer::class.java.declaredMethods.first { it.name == "newNativePlaybackIdentity" }
            .apply { isAccessible = true }.invoke(SongPlayer, song.url, song.id)
    }

    @Suppress("UNCHECKED_CAST")
    private fun identities() = field("nativeIdentityByPlayer").get(null) as MutableMap<ExoPlayer, Any?>

    private fun player(positionMs: Long): ExoPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
        when (method.name) {
            "getCurrentPosition" -> positionMs
            "getDuration" -> 200_000L
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}

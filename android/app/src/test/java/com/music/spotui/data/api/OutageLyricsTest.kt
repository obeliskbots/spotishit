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

package com.music.spotui.data.api

import android.app.Application
import android.content.ContextWrapper
import android.os.SystemClock
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.online
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Lyrics while Spotify's server fails: others stand in for them, and are not taken for its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OutageLyricsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val tokenBefore = SpotifyTokenProvider.tokenSource
    private val hooksBefore = Spotify.hooks
    private val lrclibBefore = LyricsApi.lrclib
    private var asked = 0
    private val run = System.nanoTime()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        online(context)
        SpotifyTokenProvider.tokenSource = { _, _ ->
            Result.success(SpotifyInternalToken("token-$run", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySession.changeSession(context, "cookie-lyrics-$run", "")
        // The request ends before it leaves the phone, as with a server that drops it.
        Spotify.hooks = object : SpotifyHooks {
            override fun networkAllowed(): Boolean {
                asked++
                throw java.net.SocketTimeoutException("timeout")
            }
        }
        (LyricsApi::class.java.getDeclaredField("spotifyPause").apply { isAccessible = true }.get(LyricsApi) as RetryPause).over()
        LyricsApi.lrclib = { """{"syncedLyrics":"[00:01.00] a line of the stand-in","duration":200}""" }
    }

    @After
    fun tearDown() {
        LyricsApi.lrclib = lrclibBefore
        Spotify.hooks = hooksBefore
        SpotifyTokenProvider.tokenSource = tokenBefore
        SpotifySession.changeSession(context, "", "")
        Spotify.accessToken = null
    }

    private fun song(number: Int) = SongsModel(
        number, "Song $number of $run", "Album", "Artist", "", "", spotifyTrackId = "%022d".format(number),
    )

    private fun lines(song: SongsModel): List<String> = runBlocking {
        LyricsApi.registerTracks(listOf(song))
        LyricsApi.fetch(song.title, song.singer, song.album, 200)?.lines.orEmpty().map { it.text }
    }

    private fun kept(song: SongsModel): Any? {
        val cache = LyricsApi::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(LyricsApi) as Map<*, *>
        return cache.entries.first { (it.key as String).startsWith(song.title.lowercase()) }.value
    }

    @Test
    fun lyricsThatStandInAreNotKeptAsTheSongs() {
        assertEquals(listOf("a line of the stand-in"), lines(song(1)))
        assertTrue("asked", asked > 0)
        assertEquals("shown at once when the page opens again", listOf("a line of the stand-in"), lines(song(1)))
        assertEquals("Spotify is asked again later", "Miss", kept(song(1))!!.javaClass.simpleName)
    }

    /** Ten minutes with a new song every ten seconds. */
    @Test
    fun aFailingServerIsNotAskedForEverySong() {
        val start = SystemClock.elapsedRealtime()
        for (number in 1..60) {
            LyricsApi.spotifyForSpicy(context, "%022d".format(number))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        }
        assertEquals(600_000L, SystemClock.elapsedRealtime() - start)
        println("requests for lyrics in 10 minutes of an outage: $asked")
        assertTrue("$asked requests", asked in 3..10)
    }
}

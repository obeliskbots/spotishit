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
package com.music.spotui.podcast

import android.app.Application
import android.content.Context
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

/** The lookup of an episode's file in the show's feed, with a directory and a feed that may not answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PodcastFeedLookupTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val host = "http://127.0.0.1:${socket.localPort}"
    private val requests = CopyOnWriteArrayList<String>()

    /** The status of the directory and of the feed; 0 closes the connection without an answer. */
    @Volatile private var directory = 200
    @Volatile private var feed = 200

    private val directoryBefore = PodcastFeeds.directory
    private val audioBefore = Podcasts.audioSource
    private val detailsBefore = Podcasts.detailsSource

    /** Each test has a show of its own, because answers are kept for the life of the process. */
    private val show = "A show ${count++}"

    @Before
    fun setUp() {
        PodcastFeeds.directory = "$host/search"
        // The catalog names no file of the publisher.
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio()) }
        Podcasts.detailsSource = { Result.success(episode(it)) }
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching { socket.accept().use(::answer) }
        }
    }

    @After
    fun tearDown() {
        socket.close()
        PodcastFeeds.directory = directoryBefore
        Podcasts.audioSource = audioBefore
        Podcasts.detailsSource = detailsBefore
    }

    private fun answer(client: java.net.Socket) {
        val input = client.getInputStream().bufferedReader()
        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
        while (!input.readLine().isNullOrEmpty()) Unit
        requests += path.substringBefore('?')
        val isFeed = path.startsWith("/feed")
        val status = if (isFeed) feed else directory
        if (status == 0) return
        val body = if (isFeed) {
            """<rss><channel><title>$show</title><item><title>Episode one</title><enclosure url="$host/one.mp3" type="audio/mpeg"/></item></channel></rss>"""
        } else {
            """{"results":[{"collectionName":"$show","artistName":"Someone","feedUrl":"$host/feed"}]}"""
        }
        client.getOutputStream().write("HTTP/1.1 $status X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
    }

    private fun episode(id: String) = SpotifyEpisodeDetails(id = id, name = if (id.startsWith("one")) "Episode one" else "A bonus", showId = show, showName = show)

    private fun file(id: String) = runBlocking { Podcasts.audioUrl(context, id) }?.first

    @Test
    fun aLostConnectionIsNotRememberedAsAnEpisodeWithoutAFile() {
        directory = 0
        assertNull(file("one-$show"))
        assertFalse("nothing is known about the file yet", Podcasts.withoutFile("one-$show"))
        directory = 200
        feed = 0
        assertNull(file("one-$show"))
        assertFalse(Podcasts.withoutFile("one-$show"))
        feed = 200
        assertEquals("$host/one.mp3", file("one-$show"))
    }

    /** The player holds an episode whose servers fail, and passes over one without a file. */
    @Test
    fun aFailingServerIsToldFromAnEpisodeWithoutAFile() {
        feed = 503
        assertNull(file("one-$show"))
        assertTrue("the feed's server failed", Podcasts.lookupFailed("one-$show"))
        feed = 200
        assertEquals("$host/one.mp3", file("one-$show"))
        assertNull(file("bonus-$show"))
        assertFalse("no file, although every server answered", Podcasts.lookupFailed("bonus-$show"))

        Podcasts.audioSource = { Result.failure(Spotify.SpotifyException(502, "bad gateway")) }
        assertNull(file("bonus2-$show"))
        assertTrue("the service failed", Podcasts.lookupFailed("bonus2-$show"))
    }

    @Test
    fun aDirectoryThatRefusesForNowIsAskedAgain() {
        directory = 403
        assertNull(file("one-$show"))
        directory = 200
        assertEquals("$host/one.mp3", file("one-$show"))
    }

    /** An episode only the service has does not hide the others of its show. */
    @Test
    fun anEpisodeInNoFeedDoesNotHideTheNextOne() {
        assertNull(file("bonus-$show"))
        assertTrue("the feed was read to its end", Podcasts.withoutFile("bonus-$show"))
        assertEquals("$host/one.mp3", file("one-$show"))
    }

    @Test
    fun aMissIsRememberedOnceTheFeedAnswered() {
        assertNull(file("bonus-$show"))
        val asked = requests.size
        assertNull(file("bonus-$show"))
        assertNull(runBlocking { Podcasts.audioUrl(context, "bonus-$show", refresh = true) })
        assertEquals("the directory is not asked again", asked, requests.size)
    }

    private companion object {
        var count = 0
    }
}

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
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.stream.ProviderBridge
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Checks the rows of downloads and the queue of a playlist with a download source that answers when told to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongDownloadsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val downloads = SongDownloads(scope, lengthOf = { 180_000 })
    private val earlier: ProviderBridge? = ReflectionHelpers.getStaticField(ProviderBridge.Installed::class.java, "bridge")

    /** The songs that reached the source, with the answer it can give for each. */
    private val asked = LinkedHashMap<SongsModel, (Boolean) -> Unit>()

    @Suppress("UNCHECKED_CAST")
    @Before
    fun setUp() = ProviderBridge.install(object : ProviderBridge {
        override fun download(context: Context, song: Any, callback: Any): Boolean {
            asked[song as SongsModel] = callback as (Boolean) -> Unit
            return true
        }
    })

    @After
    fun tearDown() {
        scope.cancel()
        ProviderBridge.install(earlier)
    }

    private fun song(id: Int, durationMs: Int = 200_000) =
        SongsModel(id, "Song $id", "Album", "Artist", "", "spotify:track:${"$id".padStart(22, '0')}", durationMs = durationMs)

    private fun answer(song: SongsModel, saved: Boolean) =
        asked.entries.single { it.key.url == song.url }.value(saved)

    /** Runs the main thread until [ready] holds. */
    private fun await(what: String, ready: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000L
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            assertTrue("still waiting: $what", System.currentTimeMillis() < until)
            Thread.sleep(5)
        }
    }

    @Test
    fun aRowLastsUntilTheSourceAnswers() {
        val song = song(1)
        val results = mutableListOf<Boolean>()
        downloads.start(song, app) { results += it }
        downloads.start(song, app) { results += it }
        assertEquals("the second request is refused", listOf(false), results)
        assertEquals(0, downloads.progress(song.url))
        await("the source") { asked.isNotEmpty() }

        downloads.updateProgress(song.url, 50, 200)
        downloads.updateProgress("another song", 50, 200)
        assertEquals(listOf(song to 25), downloads.snapshot())
        assertEquals(-1, downloads.progress("another song"))

        downloads.lastError = "No space left"
        answer(song, saved = false)
        await("the answer") { results.size == 2 }
        assertFalse(downloads.isDownloading(song.url))
        assertEquals("No space left", downloads.failure(song.url))
        assertEquals(-1, downloads.progress(song.url))
    }

    @Test
    fun theSourceLearnsTheLengthThatThePlayerFound() {
        downloads.start(song(2, durationMs = 0), app) { }
        downloads.start(song(3), app) { }
        await("the source") { asked.size == 2 }
        assertEquals(setOf(2 to 180_000, 3 to 200_000), asked.keys.map { it.id to it.durationMs }.toSet())
    }

    @Test
    fun aLateAnswerDoesNotEndTheNextRequest() {
        val song = song(4)
        downloads.start(song, app) { }
        await("the source") { asked.isNotEmpty() }
        val late = asked.values.single()
        downloads.calledOff(song.url)
        assertNull(downloads.failure(song.url))

        downloads.start(song, app) { }
        late(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(downloads.isDownloading(song.url))
    }

    /** A song stopped while its saved file was looked for reached its source all the same. */
    @Test
    fun aSongThatIsStoppedAtOnceDoesNotReachItsSource() {
        val song = song(5)
        val results = mutableListOf<Boolean>()
        downloads.start(song, app) { results += it }
        downloads.cancel(listOf(song.url))
        await("the end") { results.isNotEmpty() || asked.isNotEmpty() }
        assertEquals(listOf(false), results)
        assertTrue(asked.isEmpty())

        downloads.start(song, app) { results += it }
        await("the source") { asked.isNotEmpty() }
    }

    @Test
    fun aPlaylistIsSavedAFewSongsAtATime() {
        val songs = (10..15).map { song(it) }
        downloads.startAll(songs + songs, app)
        await("the first songs") { asked.size == 3 }
        rest(Duration.ofMinutes(6))
        assertEquals("the others wait for as long as it takes", songs.take(3).toSet(), asked.keys.toSet())
        assertTrue(songs.all { downloads.isPending(it.url) })
        assertFalse(downloads.isAlone(songs[0].url))
        assertTrue("a song that the listener taps meanwhile", downloads.isAlone(song(16).url))

        downloads.cancel(listOf(songs[3].url))
        answer(songs[0], saved = true)
        await("the next song") { asked.size == 4 }
        assertFalse(downloads.isPending(songs[0].url))
        assertFalse("a song that is called off does not start", downloads.isPending(songs[3].url))
        answer(songs[2], saved = false)
        await("the last song") { asked.size == 5 }
        assertEquals((songs - songs[3]).toSet(), asked.keys.toSet())
    }

    @Test
    fun aSongThatWaitsForItsSourceLetsTheOthersGoAhead() {
        val songs = (20..25).map { song(it) }
        downloads.startAll(songs, app)
        await("the first songs") { asked.size == 3 }
        downloads.step(songs[0].url, DownloadStep.Waiting("source", System.currentTimeMillis() + 600_000L))
        await("the next song") { asked.size == 4 }
        downloads.step(songs[1].url, DownloadStep.InLine("source"))
        await("the one after it") { asked.size == 5 }
        downloads.step(songs[2].url, DownloadStep.InLine())
        rest(Duration.ofMinutes(6))
        assertEquals("three at work and two that wait", 5, asked.size)
        assertTrue(downloads.isDownloading(songs[0].url))
        answer(songs[2], saved = true)
        await("the last song") { asked.size == 6 }
    }

    /** A song in line behind others, for example those that go to Google Drive, ended as timed out after some minutes. */
    @Test
    fun aSongThatWaitsForItsTurnIsNotOverdue() {
        val song = song(30)
        downloads.start(song, app) { }
        await("the source") { asked.isNotEmpty() }
        downloads.step(song.url, DownloadStep.InLine())
        ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        assertTrue(downloads.isDownloading(song.url))
    }

    private fun rest(time: Duration) = shadowOf(Looper.getMainLooper()).idleFor(time)
}

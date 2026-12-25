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

package com.music.spotui.data

import android.app.Application
import android.content.Context
import com.music.spotui.data.api.LikeQueue
import com.music.spotui.data.preferences.DownloadIndex
import com.music.spotui.data.preferences.hasStoredPlaybackSession
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.di.TrackRepeat
import com.music.spotui.podcast.PodcastProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * What public 2.2.1 left on a phone, written here as that version wrote it, is read by this one:
 * complete, empty, cut off and with values of another type. Unreadable data is empty, never an error.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OldVersionDataTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun forget() {
        resetSessionMemoryForTest()
        LikeQueue.forgetForTest()
    }

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    /** The document cut off after two thirds, and documents that hold something else. */
    private fun broken(whole: String) = listOf("", whole.take(whole.length * 2 / 3), "[]", "{}", "null", "5", "\"text\"")

    private val song = """{"id":11,"title":"A Song","album":"An Album","singer":"Somebody","coverUri":"https://i/c","url":"https://open.spotify.com/track/3n3Ppam7vgaVa1iaRUc9Lp","spotifyTrackId":"3n3Ppam7vgaVa1iaRUc9Lp","explicit":true,"durationMs":200000,"addedAt":null,"spotifyPlayable":null}"""

    @Test
    fun theDownloadListIsRead() {
        val directory = folder.newFolder("downloads")
        val audio = File(directory, "11.ogg").apply { writeBytes(ByteArray(2_000) { 1 }) }
        val index = File(directory, "index.json")
        val whole = """{"version":2,"entries":{"11":{"song":{"id":11,"title":"A Song","album":"An Album","singer":"Somebody","coverUri":"https://i/c","url":"https://open.spotify.com/track/3n3Ppam7vgaVa1iaRUc9Lp","spotifyTrackId":"3n3Ppam7vgaVa1iaRUc9Lp","explicit":true,"durationMs":200000},"path":"${audio.path.replace("\\", "\\\\")}","bytes":2000,"addedAt":1700000000000}}}"""
        index.writeText(whole)
        val entry = DownloadIndex(directory).all().single()
        assertEquals("A Song", entry.song.title)
        assertEquals(audio.path, entry.path)

        for (text in broken(whole)) {
            index.writeText(text)
            val read = DownloadIndex(directory)
            assertTrue(text, read.all().isEmpty())
            read.sweep()
            assertTrue("the song's file stays: $text", audio.isFile)
        }
    }

    /** Songs are copied from the playback cache under a name of their own; one that was cut off stayed for ever. */
    @Test
    fun aCopyThatWasCutOffIsRemovedFromTheDownloads() {
        val directory = folder.newFolder("downloads")
        val copy = File(directory, "saved-cache-123.flac").apply { writeBytes(ByteArray(2_000) { 1 }) }
        val other = File(directory, "12.flac").apply { writeBytes(ByteArray(2_000) { 1 }) }
        DownloadIndex(directory).sweep()
        assertFalse(copy.exists())
        assertTrue(other.exists())
    }

    @Test
    fun theSessionIsRead() {
        val queue = File(context.filesDir, "playback-session").apply { mkdirs() }.resolve("queue-old-1.json")
        queue.writeText("[$song,${song.replace("\"id\":11", "\"id\":12")}]")
        val record = """{"song":${song.replace("\"id\":11", "\"id\":12")},"queue":[],"songIndex":1,"spotifyContextKind":"playlist","spotifyContextId":"37i9dQZF1DXcBWIGoYBM5M","shuffle":true,"repeat":false,"trackRepeat":"LIST","queueFile":"queue-old-1.json","queueSize":2}"""
        prefs("PlaybackState").edit().putString("session", record).commit()
        val session = loadLastPlaybackSession(context)!!
        assertEquals(listOf(11, 12), session.queue.map { it.id })
        assertEquals(1, session.songIndex)
        assertEquals("playlist", session.spotifyContextKind)
        assertEquals(TrackRepeat.LIST, session.trackRepeat)
        assertEquals(0, session.details.addedByHand)

        for (text in broken(record)) {
            resetSessionMemoryForTest()
            prefs("PlaybackState").edit().putString("session", text).commit()
            assertNull(text, loadLastPlaybackSession(context))
        }
        for (text in broken(queue.readText())) {
            resetSessionMemoryForTest()
            queue.writeText(text)
            prefs("PlaybackState").edit().putString("session", record).commit()
            assertNull(text, loadLastPlaybackSession(context))
            assertTrue("kept for the next start", hasStoredPlaybackSession(context) && queue.isFile)
        }
    }

    @Test
    fun waitingLikesAreRead() {
        val whole = """[{"account":"owner","track":"3n3Ppam7vgaVa1iaRUc9Lp","song":"11","liked":true,"waits":2,"next":5,"made":7,"before":false},{"account":"owner","track":"4uLU6hMCjMI75M1A2tKUQC","song":"12","liked":false,"waits":0,"next":0,"made":8}]"""
        prefs("spotishit_like_queue").edit().putString("entries", whole).commit()
        val (first, second) = LikeQueue.entries(context)
        assertEquals("3n3Ppam7vgaVa1iaRUc9Lp", first.trackId)
        assertTrue(first.liked)
        assertEquals(false, first.before)
        assertNull(first.song)
        assertEquals("12", second.songId)
        assertEquals(false, second.liked)

        for (text in broken(whole) + "[5,null,{}]") {
            LikeQueue.forgetForTest()
            prefs("spotishit_like_queue").edit().putString("entries", text).commit()
            assertTrue(text, LikeQueue.entries(context).isEmpty())
        }
    }

    @Test
    fun thePlacesInEpisodesAreRead() {
        val stored = prefs("spotishit_podcast_progress")
        stored.edit().putString("half", "600000,1200000,0,1700000000000").putString("heard", "1200000,1200000,1,1700000000000")
            .putString("cut", "600000,12").putString("empty", "").putString("words", "a,b,c,d").commit()
        val half = PodcastProgress.entry(context, "half")!!
        assertEquals(600_000L, half.positionMs)
        assertEquals("the same place in either copy", 600_000L, half.catalogMs)
        assertEquals(597_000L, PodcastProgress.resumePosition(context, "half", 1_200_000L))
        assertEquals(597_000L, PodcastProgress.resumePosition(context, "half", 1_200_000L, inFile = true))
        assertEquals("heard to the end", 0L, PodcastProgress.resumePosition(context, "heard", 1_200_000L))
        assertNull(PodcastProgress.entry(context, "cut"))
        assertNull(PodcastProgress.entry(context, "empty"))
        assertEquals(0L, PodcastProgress.resumePosition(context, "words", 1_200_000L))
    }
}

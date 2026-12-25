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

package com.music.spotui.data.preferences

import android.app.Application
import android.content.Context
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.ui.screens.songOf
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Verifies that the listening history survives the move to its file and later restarts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningHistoryStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val file = File(context.filesDir, "history-test.json")
    private val earlier = context.getSharedPreferences("ListeningHistory", Context.MODE_PRIVATE)

    /** Opens the store as a new start of the app does. */
    private fun open() = ListeningHistoryStore(file, earlier)

    private fun awaitWrites() = ListeningHistoryStore.writer.submit {}.get()

    private fun entry(ts: Long, songId: Int) = HistoryEntry(ts = ts, songId = songId, title = "Song $songId", singer = "Artist")

    private fun storeEarlier(vararg entries: HistoryEntry) {
        val array = JSONArray(entries.map { JSONObject().put("ts", it.ts).put("songId", it.songId).put("title", it.title).put("singer", it.singer) })
        earlier.edit().putString("entries", array.toString()).commit()
    }

    @Test
    fun entriesOfEarlierVersionsAreKeptUntilTheFileIsWritten() {
        storeEarlier(entry(1_000L, 42))
        val store = open()
        assertEquals(listOf(entry(1_000L, 42)), store.entries)
        assertTrue("Reading alone removes nothing", earlier.contains("entries"))

        store.change { listOf(entry(2_000L, 43)) + it }
        awaitWrites()
        assertFalse(earlier.contains("entries"))
        assertEquals(listOf(entry(2_000L, 43), entry(1_000L, 42)), open().entries)
    }

    @Test
    fun aFailedWriteLeavesTheEarlierEntriesInPlace() {
        storeEarlier(entry(1_000L, 42))
        file.mkdirs()
        File(file, "in the way").writeText("x")
        ListeningHistoryStore(file, earlier).change { listOf(entry(2_000L, 43)) + it }
        awaitWrites()
        assertTrue(earlier.contains("entries"))
    }

    @Test
    fun theFileWinsOverEntriesThatWereNotRemovedYet() {
        open().change { listOf(entry(2_000L, 43)) }
        awaitWrites()
        storeEarlier(entry(1_000L, 42))
        assertEquals(listOf(entry(2_000L, 43)), open().entries)
    }

    @Test
    fun aNewSongIsAddedWithoutWritingTheOthersAgain() {
        val store = open()
        store.change { listOf(entry(1_000L, 41)) }
        awaitWrites()
        val written = file.readBytes()
        store.add(entry(2_000L, 42).copy(title = "Two\nlines; and more"))
        store.add(entry(2_500L, 42))
        store.add(entry(3_000L, 43))
        awaitWrites()
        assertTrue("the file is left alone", written.contentEquals(file.readBytes()))
        assertEquals(listOf(43, 42, 41), open().entries.map { it.songId })
        assertEquals(store.entries, open().entries)

        store.change { entries -> entries.filterNot { it.songId == 42 } }
        awaitWrites()
        assertEquals("removed for good", listOf(43, 41), open().entries.map { it.songId })
        store.add(entry(4_000L, 44))
        store.writeWhole()
        assertTrue("whoever copies the file gets every entry", file.readText().contains("Song 44"))
        assertEquals(listOf(44, 43, 41), open().entries.map { it.songId })
    }

    @Test
    fun whatThePlayerWasGivenIsKeptAndPlaysAgain() {
        val song = entry(1_000L, 42).copy(url = "spotify:track:0123456789012345678901", trackId = "0123456789012345678901")
        open().change { listOf(song) }
        awaitWrites()
        assertEquals(listOf(song), open().entries)
        val again = runBlocking { songOf(song) }
        assertEquals(song.url to song.trackId, again?.url to again?.spotifyTrackId)
    }

    @Test
    fun aSongOfAnEarlierVersionIsFoundInTheCountedPlays() {
        ListeningStats.init(context)
        ListeningStats.record(Song("0123456789012345678901", "Song 42", "Artist", null), playedMs = 1_000L, countsAsPlay = true)
        val now = System.currentTimeMillis()
        assertEquals("0123456789012345678901", runBlocking { songOf(entry(now, 42)) }?.spotifyTrackId)
        assertNull("Never counted", runBlocking { songOf(entry(now, 43)) })
    }

    @Test
    fun aSongIsNotLoggedTwiceInARowAndCanBeRemoved() {
        addListeningHistory(context, entry(100L, 1))
        addListeningHistory(context, entry(150L, 1))
        addListeningHistory(context, entry(200L, 2))
        assertEquals(listOf(entry(200L, 2), entry(100L, 1)), getListeningHistory(context))

        removeListeningHistory(context, entry(100L, 1))
        assertEquals(listOf(entry(200L, 2)), getListeningHistory(context))
        clearListeningHistory(context)
        assertTrue(getListeningHistory(context).isEmpty())
        awaitWrites()
    }
}

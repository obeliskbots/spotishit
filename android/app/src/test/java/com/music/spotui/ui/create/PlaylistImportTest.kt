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

package com.music.spotui.ui.create

import android.app.Application
import android.os.Looper
import com.metrolist.spotify.Spotify
import com.music.spotui.update.ShownError
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What an import makes of songs whose search gets no answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistImportTest {

    private val tracks = List(6) { CsvTrack(it + 2, "Song $it", "Artist") }

    private fun found(track: CsvTrack) = ImportedSong(track.title, track.title, track.artist, "", "", 0, false)

    /** Runs an import with [find] beside the main thread, which receives its progress. */
    private fun import(progress: (Int, Int) -> Unit = { _, _ -> }, find: (CsvTrack) -> ImportedSong?): Result<List<ImportRow>> {
        var result: Result<List<ImportRow>>? = null
        val worker = thread { result = runCatching { runBlocking { PlaylistImport.matchAll(tracks, progress) { find(it) } } } }
        while (worker.isAlive) {
            shadowOf(Looper.getMainLooper()).idle()
            worker.join(5)
        }
        return result!!
    }

    @Test
    fun aSongWithoutAnAnswerIsLookedUpAgain() {
        val asked = ConcurrentHashMap<Int, AtomicInteger>()
        var last = 0 to 0
        val rows = import({ done, found -> last = done to found }) { track ->
            val times = asked.getOrPut(track.line) { AtomicInteger() }.incrementAndGet()
            if (track.line == 4 && times == 1) throw IOException("connection lost")
            if (track.line == 5) null else found(track)
        }.getOrThrow()
        assertEquals(tracks, rows.map { it.source })
        assertEquals(listOf("Song 0", "Song 1", "Song 2", null, "Song 4", "Song 5"), rows.map { it.match?.title })
        assertEquals(mapOf(2 to 1, 3 to 1, 4 to 2, 5 to 1, 6 to 1, 7 to 1), asked.mapValues { it.value.get() }.toSortedMap())
        assertEquals(6 to 5, last)
    }

    @Test
    fun aSongTheServerRefusesLeavesTheOthers() {
        val rows = import { track -> if (track.line == 4) throw Spotify.SpotifyException(503, "busy") else found(track) }.getOrThrow()
        assertEquals(listOf("Song 0", "Song 1", null, "Song 3", "Song 4", "Song 5"), rows.map { it.match?.title })
    }

    @Test
    fun aServerThatRefusesEverySongDoesNotListThemAsNotFound() {
        val failure = import { throw Spotify.SpotifyException(503, "busy") }.exceptionOrNull()
        assertTrue("$failure", failure is ShownError)
    }

    @Test
    fun aLostConnectionDoesNotListSongsAsNotFound() {
        val failure = import { track -> if (track.line < 5) found(track) else throw IOException("connection lost") }.exceptionOrNull()
        assertTrue("$failure", failure is ShownError)
        assertEquals("Couldn't reach Spotify. Check your connection.", failure!!.message)
    }
}

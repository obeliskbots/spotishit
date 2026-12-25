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

package com.music.spotui.additions

import android.app.Application
import com.music.spotui.playlistedit.AddCandidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The chips of the Add to this playlist page and what they show while the engines answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EngineSearchTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val asked = ArrayList<String>()

    private fun song(id: String, title: String = id) = AddCandidate(id, title, "Artist", "", 180_000, false)

    private fun engine(id: String, answer: () -> List<AddCandidate>) = SongEngine(id, id) { text ->
        synchronized(asked) { asked += "$id:$text" }
        answer()
    }

    private val gone = songRow("gone", "", "Song", "Artist", "", "", false, 180_000, null)

    @Test
    fun theChipsStartWithSpotifyAndNeedASecondEngine() = runBlocking {
        val alone = EngineSearch(null) { listOf(SongEngines.spotify) }
        alone.open(context)
        assertEquals(emptyList<Pair<String, String>>(), alone.chips)
        val both = EngineSearch(null) { listOf(SongEngines.spotify, engine("tube") { emptyList() }) }
        assertEquals(emptyList<Pair<String, String>>(), both.chips)
        both.open(context)
        assertEquals(listOf("spotify", "tube"), both.chips.map { it.first })
        assertTrue(both.inCatalog)
    }

    @Test
    fun aChosenEngineAnswersAloneAndIsAskedOnce() = runBlocking {
        val search = EngineSearch(null) { listOf(engine("spotify") { listOf(song("a")) }, engine("tube") { listOf(song("b"), song("b")) }) }
        search.open(context)
        search.chosen = "tube"
        assertNull(search.found("text"))
        repeat(2) { search.read("text") }
        assertEquals(listOf("b"), search.found("text")?.getOrThrow()?.map { it.id })
        assertEquals(listOf("tube:text"), asked)
    }

    @Test
    fun anOpenExtensionIsAskedAlone() = runBlocking {
        val search = EngineSearch(null) { listOf(engine("spotify") { listOf(song("a")) }, engine("tube") { listOf(song("b")) }, engine("server") { listOf(song("c")) }) }
        search.open(context)
        assertEquals("Spotify is no extension, and this phone follows them", listOf("tube", "server", PhoneMusic.ID), search.extensions.map { it.id })
        assertNull(search.extension)
        search.extensionsOpen = true
        assertFalse(search.inCatalog)
        assertEquals("tube", search.extension?.id)
        search.choose(search.extensions[1])
        search.read("text")
        assertEquals(listOf("c"), search.found("text")?.getOrThrow()?.map { it.id })
        assertEquals(listOf("server:text"), asked)
        search.extensionsOpen = false
        assertTrue("the chips search as before", search.inCatalog)
        search.extensionsOpen = true
        assertEquals("the chosen one stays", "server", search.extension?.id)
    }

    @Test
    fun aFailedEngineIsAskedAgain() = runBlocking {
        var broken = true
        val search = EngineSearch(null) { listOf(engine("tube") { if (broken) error("no connection") else listOf(song("b")) }) }
        search.open(context)
        search.chosen = "tube"
        search.read("text")
        assertTrue(search.found("text")!!.isFailure)
        broken = false
        search.read("text")
        assertEquals(1, search.found("text")?.getOrThrow()?.size)
    }

    @Test
    fun aRemovedSongIsLookedForInAllEnginesAtOnce() = runBlocking {
        val search = EngineSearch(gone) {
            listOf(engine("spotify") { listOf(song("other")) }, engine("tube") { listOf(song("same", "Song")) }, engine("off") { error("off") })
        }
        assertFalse(search.inCatalog)
        search.open(context)
        assertEquals(EngineSearch.ALL, search.chips.first().first)
        search.read("text")
        assertEquals(listOf("same", "other"), search.found("text")?.getOrThrow()?.map { it.id })
    }
}

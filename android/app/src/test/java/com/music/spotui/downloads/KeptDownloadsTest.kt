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
package com.music.spotui.downloads

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeptDownloadsTest {

    private fun song(id: Int, url: String = "q$id") = SongsModel(id, "Song $id", "", "", "", url)

    @Test
    fun missingSkipsSavedBlankAndRepeatedRows() {
        val songs = listOf(song(1), song(2), song(3, url = ""), song(4, url = "q2"), song(5))
        val missing = KeptDownloads.missing(songs, saved = setOf(1), limit = 10)
        assertEquals(listOf(2, 5), missing.map { it.id })
    }

    @Test
    fun missingStopsAtTheLimit() {
        val songs = (1..10).map { song(it) }
        assertEquals(listOf(1, 2, 3), KeptDownloads.missing(songs, emptySet(), 3).map { it.id })
        assertTrue(KeptDownloads.missing(songs, emptySet(), 0).isEmpty())
    }

    /** A song came back with the next pass over its kept playlist after the listener had removed it. */
    @Test
    fun aRemovedSongStaysAwayUntilItIsDownloadedAgain() {
        val context = RuntimeEnvironment.getApplication()
        val songs = (1..3).map { song(it) }
        fun next() = KeptDownloads.toDownload(context, songs, setOf(1), 10).map { it.id }
        KeptDownloads.removed(context, "q2")
        assertEquals(listOf(3), next())
        KeptDownloads.wanted(context, "q2")
        assertEquals(listOf(2, 3), next())
    }

    @Test
    fun keepingAgainUpdatesNameAndCoverOnly() {
        val first = KeptList(KeptDownloads.PLAYLIST, "p1", "Old name", "a.jpg", since = 10, lastSync = 50, total = 20, saved = 18)
        val lists = KeptDownloads.upsert(listOf(first), KeptList(KeptDownloads.PLAYLIST, "p1", "New name", "", since = 99))
        val kept = lists.single()
        assertEquals("New name", kept.name)
        assertEquals("a.jpg", kept.cover)
        assertEquals(10L, kept.since)
        assertEquals(18, kept.saved)
    }

    @Test
    fun keepingAnotherListAddsItAtTheEnd() {
        val liked = KeptList(KeptDownloads.LIKED, KeptDownloads.LIKED_ID, "Liked Songs", "", since = 1)
        val lists = KeptDownloads.upsert(listOf(liked), KeptList(KeptDownloads.PLAYLIST, "p2", "Mix", "", since = 2))
        assertEquals(listOf("liked:liked", "playlist:p2"), lists.map { it.key })
    }

    @Test
    fun listsSurviveEncodingAndDropUnknownOrRepeatedEntries() {
        val lists = listOf(
            KeptList(KeptDownloads.PLAYLIST, "p1", "Mix", "c.jpg", since = 5, lastSync = 7, total = 3, saved = 2, lastAdded = 1, lastError = "Couldn't read the list"),
            KeptList(KeptDownloads.LIKED, KeptDownloads.LIKED_ID, "Liked Songs", "", since = 6),
        )
        assertEquals(lists, KeptDownloads.decode(KeptDownloads.encode(lists)))
        val odd = """[{"kind":"album","id":"a"},{"kind":"playlist","id":""},{"kind":"playlist","id":"x"},{"kind":"playlist","id":"x","name":"again"}]"""
        val decoded = KeptDownloads.decode(odd)
        assertEquals(1, decoded.size)
        assertNull(decoded.single().lastError)
        assertTrue(KeptDownloads.decode("{").isEmpty())
    }
}

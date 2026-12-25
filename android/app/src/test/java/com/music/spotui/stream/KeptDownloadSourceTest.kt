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

package com.music.spotui.stream

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The source that stays with a song for its later downloads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeptDownloadSourceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private fun song(id: String) =
        SongsModel(id = id.hashCode(), title = "Song", album = "Album", singer = "Singer", coverUri = "", url = "spotify:track:$id", spotifyTrackId = id)

    @Test
    fun theKeptSourceIsAskedFirstAndTheUsualOrderFollows() {
        val turn = DownloadTurn(chosen = null, kept = "youtube")
        assertEquals("youtube", turn.only)
        assertTrue(turn.next())
        assertNull(turn.only)
        assertFalse("nothing is asked twice", turn.next())
    }

    @Test
    fun aSourceChosenForThisDownloadIsTheOnlyOne() {
        val turn = DownloadTurn(chosen = "qobuz", kept = "youtube")
        assertEquals("qobuz", turn.only)
        assertFalse(turn.next())
    }

    @Test
    fun aSongWithoutAChoiceUsesTheUsualOrder() {
        val turn = DownloadTurn(chosen = null, kept = null)
        assertNull(turn.only)
        assertFalse(turn.next())
    }

    @Test
    fun automaticEndsTheKeptSourceBeforeItsOwnDownloadBegins() {
        val song = song("3".repeat(22))
        SongSources.keepDownload(context, song, "youtube")
        var asked = "not started"
        SongSources.downloadFrom(context, song, null, start = { done ->
            asked = SongSources.keptDownload(context, song)
            done(true)
        }) {}
        assertEquals("the usual order must not begin with the kept source", "", asked)
        assertEquals("", SongSources.keptDownload(context, song))
    }

    @Test
    fun onlyASourceThatSavedTheSongIsKept() {
        val song = song("4".repeat(22))
        SongSources.keepDownload(context, song, "youtube")
        SongSources.downloadFrom(context, song, "qobuz", start = { done -> done(false) }) {}
        assertEquals("youtube", SongSources.keptDownload(context, song))
        SongSources.downloadFrom(context, song, "qobuz", start = { done -> done(true) }) {}
        assertEquals("qobuz", SongSources.keptDownload(context, song))
    }

    @Test
    fun theChoiceBelongsToOneSongAndDoesNotTouchPlaying() {
        val one = song("1".repeat(22))
        val two = song("2".repeat(22))
        SongSources.keepDownload(context, one, "youtube")
        assertEquals("youtube", SongSources.keptDownload(context, one))
        assertEquals("", SongSources.keptDownload(context, two))
        assertEquals("", SongSources.pinnedKind(context, one))
        assertTrue("the playback cache still serves the song", Tune.cacheAllowed(context, one))
        SongSources.keepDownload(context, one, null)
        assertEquals("", SongSources.keptDownload(context, one))
    }
}

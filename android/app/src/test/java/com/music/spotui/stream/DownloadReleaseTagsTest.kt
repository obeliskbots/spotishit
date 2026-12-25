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

import com.music.spotui.data.entity.SongsModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GitHub issue 6: saved files carry the track's position on its album, so players sort an album
 * in order. [DownloadMetadata.command] receives those details from [DownloadTrackInfo].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DownloadReleaseTagsTest {

    private val song = SongsModel(
        id = 1,
        title = "Song",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "",
        spotifyTrackId = "4Do4JWdvKWwIAuR0e931Zb",
    )

    @Test
    fun releaseDetailsBecomeTags() {
        val info = DownloadTrackInfo.Info(3, 12, 1, "Artist, Guest", "2021-03-05")
        val command = DownloadMetadata.command(song, File("in.mp3"), null, File("out.mp3"), null, info)
        assertTrue(command, command.contains("\"track=3/12\""))
        assertTrue(command, command.contains("\"disc=1\""))
        assertTrue(command, command.contains("\"album_artist=Artist, Guest\""))
        assertTrue(command, command.contains("\"date=2021-03-05\""))
    }

    @Test
    fun onlyCatalogSongsAreAskedForAgain() {
        assertTrue(DownloadTrackInfo.isCatalogId("4Do4JWdvKWwIAuR0e931Zb"))
        assertFalse(DownloadTrackInfo.isCatalogId(""))
        assertFalse(DownloadTrackInfo.isCatalogId("yt:dQw4w9WgXcQ"))
        assertFalse(DownloadMetadata.Prepared(File("a.m4a"), DownloadMetadata.Prepared.Status.PARTLY).tagged())
    }

    @Test
    fun missingDetailsAreLeftOut() {
        val partial = DownloadTrackInfo.Info(7, null, null, null, null)
        val command = DownloadMetadata.command(song, File("in.m4a"), null, File("out.m4a"), null, partial)
        assertTrue(command, command.contains("\"track=7\""))
        assertFalse(command, command.contains("disc="))
        assertFalse(command, command.contains("album_artist="))
        val none = DownloadMetadata.command(song, File("in.m4a"), null, File("out.m4a"), null)
        assertFalse(none, none.contains("track="))
    }

    @Test
    fun releaseDateKeepsOnlyTheDay() {
        assertEquals("2021-03-05", DownloadTrackInfo.shortDate("2021-03-05T00:00:00Z"))
        assertEquals("1999", DownloadTrackInfo.shortDate("1999"))
    }
}

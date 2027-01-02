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

package com.music.spotui.ui.notification

import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The session gets one set of details per song, and a new one as soon as any part of it changes. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SessionMetadataMemoTest {
    private val memo = SessionMetadataMemo()
    private val base = MediaMetadata.Builder().setTitle("Fall Away").build()
    private val cover = byteArrayOf(1, 2, 3)

    private fun details(
        base: MediaMetadata = this.base,
        title: String = "Fall Away",
        artist: String = "Twenty One Pilots",
        album: String = "Twenty One Pilots",
        coverUri: String = "https://i.scdn.co/image/fall-away",
        cover: ByteArray? = this.cover,
    ) = memo.resolve(base, title, artist, album, coverUri, cover)

    @Test
    fun anUnchangedSongKeepsItsDetails() {
        val first = details()
        assertSame(first, details())
        assertEquals("Twenty One Pilots", first.artist.toString())
        assertArrayEquals(cover, first.artworkData)
    }

    @Test
    fun everyChangedPartGivesNewDetails() {
        assertEquals("Addict With A Pen", changed { details(title = "Addict With A Pen") }.title.toString())
        assertEquals("Joji", changed { details(artist = "Joji") }.artist.toString())
        assertEquals("Clancy", changed { details(album = "Clancy") }.albumTitle.toString())
        assertEquals("https://i.scdn.co/image/b", changed { details(coverUri = "https://i.scdn.co/image/b") }.artworkUri.toString())
        assertArrayEquals(byteArrayOf(4), changed { details(cover = byteArrayOf(4)) }.artworkData)
        assertEquals(1994, changed { details(base = base.buildUpon().setReleaseYear(1994).build()) }.releaseYear)
    }

    @Test
    fun aCoverThatArrivesLaterIsAdded() {
        assertEquals(null, details(cover = null).artworkData)
        assertArrayEquals(cover, details().artworkData)
    }

    /** A car's own media screen reads the cover from an address of the app instead of the web. */
    @Test
    fun theCoverCanHaveAnAddressOfTheApp() {
        val inCar = SessionMetadataMemo { android.net.Uri.parse("content://app/cover") }
        val shown = inCar.resolve(base, "Fall Away", "Twenty One Pilots", "", "https://i.scdn.co/image/fall-away", null)
        assertEquals("content://app/cover", shown.artworkUri.toString())
    }

    private fun changed(details: () -> MediaMetadata): MediaMetadata {
        val before = this.details()
        return details().also { assertNotSame(before, it) }
    }
}

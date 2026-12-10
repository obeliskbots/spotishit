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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionMetadataTest {

    @Test
    fun stalePreviousTrackMetadataAndArtworkDataAreReplacedByCurrentSongState() {
        val resolved = computeMergedSessionMetadata(
            baseTitle = "Gabriel Buds",
            baseArtist = "Green",
            baseAlbum = "Old Album",
            baseArtworkUri = "https://i.scdn.co/image/old-cover",
            title = "Rip Out Your Eyes",
            artist = "Marino",
            album = "Singles",
            coverUri = "https://i.scdn.co/image/marino-cover",
        )

        assertEquals("Rip Out Your Eyes", resolved.title)
        assertEquals("Marino", resolved.artist)
        assertEquals("Singles", resolved.album)
        assertEquals("https://i.scdn.co/image/marino-cover", resolved.artworkUriString)
        assertTrue(resolved.clearArtworkData)
    }

    @Test
    fun missingPluginArtworkUriIsFilledAndLocalPathsAreNormalized() {
        val resolved = computeMergedSessionMetadata(
            baseTitle = "Local Saved Track",
            baseArtist = "Indie Artist",
            baseAlbum = null,
            baseArtworkUri = null,
            title = "Local Saved Track",
            artist = "Indie Artist",
            album = "Downloads",
            coverUri = "/storage/emulated/0/Music/art.jpg",
        )

        assertEquals("file:///storage/emulated/0/Music/art.jpg", resolved.artworkUriString)
        assertEquals("Downloads", resolved.album)
        assertTrue(resolved.clearArtworkData)
    }

    @Test
    fun trackChangeWithBlankCoverDropsStaleArtworkInsteadOfKeepingPreviousCover() {
        val resolved = computeMergedSessionMetadata(
            baseTitle = "The Craving (Jenna's version)",
            baseArtist = "Twenty One Pilots",
            baseAlbum = "Clancy",
            baseArtworkUri = "https://i.scdn.co/image/craving",
            title = "Feel It",
            artist = "d4vd",
            album = "",
            coverUri = "",
        )

        assertEquals("Feel It", resolved.title)
        assertEquals("d4vd", resolved.artist)
        assertNull(resolved.artworkUriString)
        assertTrue(resolved.clearArtworkData)
    }

    @Test
    fun identicalArtworkPreservesExistingBitmapData() {
        val resolved = computeMergedSessionMetadata(
            baseTitle = "Feel It",
            baseArtist = "d4vd",
            baseAlbum = "Singles",
            baseArtworkUri = "https://i.scdn.co/image/feel-it",
            title = "Feel It",
            artist = "d4vd",
            album = "Singles",
            coverUri = "https://i.scdn.co/image/feel-it",
        )

        assertFalse(resolved.clearArtworkData)
        assertEquals("https://i.scdn.co/image/feel-it", resolved.artworkUriString)
    }

    @Test
    fun contentAndHttpArtworkUrisPreserveScheme() {
        assertEquals(
            "content://media/external/audio/albumart/42",
            normalizeSessionArtworkUriString("content://media/external/audio/albumart/42"),
        )
        assertEquals(
            "https://i.scdn.co/image/abc",
            normalizeSessionArtworkUriString(" https://i.scdn.co/image/abc "),
        )
        assertNull(normalizeSessionArtworkUriString("   "))
    }
}

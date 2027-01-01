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

package com.music.spotui.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the media ids of the Android Auto library tree: they are built and read back unchanged. */
class CarIdsTest {

    @Test
    fun albumIdsRoundTripNamesWithSlashesSpacesAndPlusSigns() {
        val id = CarIds.album("AC/DC + Friends: Live & Loud", "Bob's Band")
        val album = CarIds.parseAlbum(id)
        assertEquals("AC/DC + Friends: Live & Loud", album?.name)
        assertEquals("Bob's Band", album?.artist)
    }

    @Test
    fun albumIdsWrittenByUriEncodeAreStillRead() {
        // android.net.Uri.encode writes a space as %20 and keeps letters, digits and -_.!~*'().
        val album = CarIds.parseAlbum("album/Hello%20World%20%2B%20More/The%20Band")
        assertEquals("Hello World + More", album?.name)
        assertEquals("The Band", album?.artist)
    }

    @Test
    fun artistAndTopTrackIdsCarryTheIdAndName() {
        assertEquals(CarIds.Artist("4Z8W4fKeB5YxbusRsdQVPb", "Radiohead"), CarIds.parseArtist(CarIds.artist("4Z8W4fKeB5YxbusRsdQVPb", "Radiohead")))
        assertEquals(CarIds.Artist("abc", "Sigur Rós / Live"), CarIds.parseTopTracks(CarIds.topTracks("abc", "Sigur Rós / Live")))
        assertNull(CarIds.parseArtist("artist/"))
        assertNull(CarIds.parseArtist(CarIds.playlist("x")))
    }

    @Test
    fun searchShowAndPlaylistIdsRoundTrip() {
        assertEquals("rock & roll 2024", CarIds.parseSearch(CarIds.search("rock & roll 2024")))
        assertEquals("show1", CarIds.parseShow(CarIds.show("show1")))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", CarIds.parsePlaylist(CarIds.playlist("37i9dQZF1DXcBWIGoYBM5M")))
        assertNull(CarIds.parsePlaylist("playlist/"))
    }

    @Test
    fun shuffleRowsNameOnlyTrackLists() {
        assertEquals(CarIds.LIKED, CarIds.parseShuffle(CarIds.shuffle(CarIds.LIKED)))
        val albumList = CarIds.album("Name/With Slash", "Artist")
        assertEquals(albumList, CarIds.parseShuffle(CarIds.shuffle(albumList)))
        assertNull(CarIds.parseShuffle(CarIds.shuffle(CarIds.HOME)))
        assertNull(CarIds.parseShuffle(CarIds.LIKED))
    }

    @Test
    fun radioIdsCarryTheSeedAndTitle() {
        val radio = CarIds.parseRadio(CarIds.radio(CarIds.Seed.ARTIST, "id1", "AC/DC"))
        assertEquals(CarIds.Radio(CarIds.Seed.ARTIST, "id1", "AC/DC"), radio)
        assertEquals(CarIds.Seed.TRACK, CarIds.parseRadio(CarIds.radio(CarIds.Seed.TRACK, "t", "Song"))?.seed)
        assertNull(CarIds.parseRadio("radio/album/x/y"))
        assertNull(CarIds.parseRadio("radio/track//y"))
    }

    @Test
    fun trackListsAndShuffleRowsAreRecognised() {
        listOf(CarIds.LIKED, CarIds.DOWNLOADS, CarIds.playlist("p"), CarIds.album("a", "b"), CarIds.topTracks("i", "n"))
            .forEach {
                assertTrue(it, CarIds.isTrackList(it))
                assertTrue(it, CarIds.hasShuffleRow(it))
            }
        listOf(CarIds.NEW_EPISODES, CarIds.show("s"), CarIds.search("q")).forEach {
            assertTrue(it, CarIds.isTrackList(it))
            assertFalse(it, CarIds.hasShuffleRow(it))
        }
        listOf(CarIds.ROOT, CarIds.HOME, CarIds.LIBRARY, CarIds.PODCASTS, CarIds.PLAYLISTS, CarIds.ARTISTS, CarIds.artist("i", "n"))
            .forEach { assertFalse(it, CarIds.isTrackList(it)) }
    }

    @Test
    fun actionsAreRecognised() {
        assertTrue(CarIds.isAction(CarIds.RESUME))
        assertTrue(CarIds.isAction(CarIds.shuffle(CarIds.LIKED)))
        assertTrue(CarIds.isAction(CarIds.radio(CarIds.Seed.TRACK, "t", "x")))
        assertFalse(CarIds.isAction(CarIds.LIKED))
    }

    @Test
    fun foldersAreNoTrackLists() {
        assertEquals("f1", CarIds.parseFolder(CarIds.folder("f1")))
        assertNull(CarIds.parseFolder(CarIds.playlist("f1")))
        assertNull(CarIds.parseFolder("folder/"))
        assertEquals(false, CarIds.isTrackList(CarIds.folder("f1")))
    }
}

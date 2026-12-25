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

package com.music.spotui.local

import android.net.Uri
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.localFolderRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The pages of the phone's own music: which songs and albums each address shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LocalGroupTest {
    private var next = 0L

    private fun song(title: String, artist: String, album: String, albumId: Long, folder: String = "/sdcard/Music") = LocalSong(
        id = ++next, contentUri = Uri.parse("content://media/$next"), filePath = "$folder/$title.mp3", title = title, artist = artist,
        album = album, albumId = albumId, albumArtUri = Uri.parse("content://art/$albumId"), durationMs = 180_000, dateAddedSec = next,
        folderPath = folder, folderName = folder.substringAfterLast('/'),
    )

    private val one = song("One", "Ada", "First", 1)
    private val two = song("Two", "Ada", "Second", 2)
    private val guest = song("Guest", "Ada", "Mixed", 3, "/sdcard/Music/50% off?")
    private val other = song("Other", "Bo", "Mixed", 3)
    private val twin = song("Twin", "Bo", "First", 4)
    private val nameless = song("Memo", LocalSong.UNKNOWN_ARTIST, "Recordings", 5, "")

    private fun album(vararg songs: LocalSong) = songs.first().let { LocalAlbum(it.albumId, it.album, it.artist, it.albumArtUri, songs.toList()) }

    private val library = LocalLibrarySnapshot(
        hasPermission = true,
        songs = listOf(one, two, guest, other, twin, nameless),
        albums = listOf(album(one), album(two), album(other, guest), album(twin), album(nameless)),
        artists = listOf(
            LocalArtist("Ada", one.albumArtUri, listOf(guest, one, two)),
            LocalArtist("Bo", other.albumArtUri, listOf(other, twin)),
            LocalArtist(LocalSong.UNKNOWN_ARTIST, null, listOf(nameless)),
        ),
        folders = listOf(LocalFolder(guest.folderPath, guest.folderName, listOf(guest)), LocalFolder("", "Music", listOf(nameless))),
    )

    /** What the page behind [route] shows, read from the address as the navigation reads it. */
    private fun open(route: String): LocalGroup? {
        val address = Uri.parse("app://$route")
        return LocalGroup.find(library, LocalGroup.Kind.valueOf(address.lastPathSegment!!), address.getQueryParameter("key").orEmpty())
    }

    @Test
    fun anAlbumIsFoundByItsIdAndLeadsToTheOthersOfItsArtist() {
        val page = open(localAlbumRoute(1, "First"))!!
        assertEquals(listOf(one), page.songs)
        assertEquals("Ada", page.artist)
        assertEquals(listOf("Second", "Mixed"), page.albums.map { it.name })
        assertEquals("the other album of that name", listOf(twin), open(localAlbumRoute(4, "First"))!!.songs)
    }

    @Test
    fun anArtistShowsAlsoAlbumsSharedWithOthers() {
        val page = open(localArtistRoute("Ada"))!!
        assertEquals(listOf(guest, one, two), page.songs)
        assertEquals(listOf("First", "Second", "Mixed"), page.albums.map { it.name })
        assertEquals("", page.artist)
    }

    @Test
    fun aFolderIsFoundWhateverItsNameHolds() {
        assertEquals(listOf(guest), open(localFolderRoute(library.folders[0]))!!.songs)
        assertEquals("a folder without a path", listOf(nameless), open(localFolderRoute(library.folders[1]))!!.songs)
    }

    @Test
    fun filesWithoutAnArtistAreNotOneArtistsAlbums() {
        assertEquals(emptyList<LocalAlbum>(), open(localArtistRoute(LocalSong.UNKNOWN_ARTIST))!!.albums)
    }

    @Test
    fun aGroupThatIsGoneIsNotFound() {
        assertNull(open(localArtistRoute("Nobody")))
        assertNull(open(localAlbumRoute(9, "First")))
    }
}

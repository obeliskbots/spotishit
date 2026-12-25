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

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.di.SavedCopy
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.playlistedit.PlaylistEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Which file on the phone a playlist means by a local file, and how its row looks without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistFilesTest {
    private fun file(id: Long, title: String, artist: String, seconds: Int, album: String = "Unknown album", name: String = "$title.mp3") = LocalSong(
        id = id, contentUri = Uri.parse("content://media/external/audio/media/$id"), filePath = "/storage/emulated/0/Music/$name",
        title = title, artist = artist, album = album, albumId = 0L, albumArtUri = null, durationMs = seconds * 1000L + 400L,
        dateAddedSec = 0L, folderPath = "/storage/emulated/0/Music", folderName = "Music",
    )

    /** Answers every query with [files]; columns they do not name are empty. */
    private class MediaLibrary(private vararg val files: Map<String, Any>) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) =
            MatrixCursor(projection!!).apply { files.forEach { file -> addRow(projection.map { file[it] }) } }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private fun find(wanted: SpotifyLocalFile, vararg files: LocalSong) = LocalFileIndex(files.toList()).find(wanted)?.id

    @Test
    fun anAlbumGoesByItsTrackNumbers() {
        val zebra = file(1, "Zebra", "Artist", 40).copy(track = 1001)
        val moon = file(2, "Moon", "Artist", 40).copy(track = 2001)
        val apple = file(3, "Apple", "Artist", 40).copy(track = 1002)
        val untagged = file(4, "Aardvark", "Artist", 40)
        assertEquals(listOf(zebra, apple, moon, untagged), LocalLibraryStore.inAlbumOrder(listOf(untagged, apple, moon, zebra)))
    }

    @Test
    fun theSameFileIsFoundAmongSongsOfThatTitle() {
        val wanted = SpotifyLocalFile("Juice WRLD", "4", "No Hook", 140_000)
        val own = file(1, "No Hook", "Juice WRLD", 140, "4")
        assertEquals(1L, find(wanted, file(2, "No Hook", "Somebody Else", 140), own, file(3, "No Hooks", "Juice WRLD", 140)))
        assertEquals("the album decides between two copies", 1L, find(wanted, file(4, "No Hook", "Juice WRLD", 140, "Leaks"), own))
        assertEquals("a copy of the same length comes first", 1L, find(wanted.copy(album = ""), file(5, "No Hook", "Juice WRLD", 147), own))
    }

    @Test
    fun spellingAndGuestsDoNotMatter() {
        val wanted = SpotifyLocalFile("Beyoncé, Jay-Z", "", "Déjà Vu (feat. JAY-Z)", 240_000)
        assertEquals(1L, find(wanted, file(1, "Deja vu", "BEYONCE", 241)))
    }

    @Test
    fun aFileWithoutTagsIsKnownByItsNameAndLength() {
        val wanted = SpotifyLocalFile("", "", "comehelpglo - oxycodone", 81_000)
        assertEquals(1L, find(wanted, file(1, "comehelpglo - oxycodone", LocalSong.UNKNOWN_ARTIST, 81)))
        assertEquals("tagged on the phone only", 2L, find(wanted, file(2, "oxycodone", "comehelpglo", 81, name = "comehelpglo - oxycodone.m4a")))
        assertNull("another length", find(wanted, file(3, "comehelpglo - oxycodone", LocalSong.UNKNOWN_ARTIST, 95)))
    }

    @Test
    fun anotherRecordingIsNotTheFile() {
        val wanted = SpotifyLocalFile("Yung Lean", "Unknown Memory", "ORROZ", 94_000)
        assertNull(find(wanted, file(1, "ORROZ", "Another Artist", 94)))
        assertNull(find(wanted, file(2, "ORROZ", "Yung Lean", 180)))
        assertNull(find(wanted, file(3, "ORROZ (slowed)", "Yung Lean", 94)))
        assertNull(find(wanted))
    }

    @Test
    fun theRowPlaysTheCopyInTheMediaLibrary() = runBlocking(Dispatchers.IO) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(LocalLibraryStore.audioPermission())
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, MediaLibrary(
            mapOf("_id" to 7L, "title" to "What you say", "artist" to "<unknown>", "duration" to 140_200L, "_data" to "/storage/emulated/0/Music/What you say.mp3"),
            mapOf("_id" to 8L, "title" to "No Hook", "artist" to "Juice WRLD", "duration" to 140_300L, "_data" to "/storage/emulated/0/Music/No Hook.mp3"),
        ))

        val rows = listOf("Juice+WRLD:4:No+Hook:140", "::What+you+say:140", "Juice+WRLD::Another+Song:140")
            .map { PlaylistFiles.songOf("spotify:local:$it")!! }
        val library8 = "content://media/external/audio/media/8"
        assertEquals(listOf(library8, "content://media/external/audio/media/7", null), rows.map { savedPlaybackPath(app, it, it.url) })
        assertEquals("the queue and the start agree", library8, SavedCopy.path(app, rows[0]))
        assertEquals(setOf(rows[0].id, rows[1].id), downloadedTrackIds(app, rows))
        assertTrue("own files are never offered for removal", DownloadDeletion.targetsFor(app, rows).isEmpty())
    }

    @Test
    fun rowsOfEqualLengthAreDifferentSongs() {
        val one = PlaylistFiles.songOf("spotify:local:Juice+WRLD:4:No+Hook:140")!!
        val two = PlaylistFiles.songOf("spotify:local:::What+you+say:140")!!
        assertNotEquals(one.id, two.id)
        assertNotEquals(one.url, two.url)
        assertEquals(listOf("No Hook", "Juice WRLD", "4", 140_000, "", false),
            listOf(one.title, one.singer, one.album, one.durationMs, one.spotifyTrackId, one.spotifyPlayable))
        assertNull(PlaylistFiles.songOf("spotify:track:6UelLqGlWMcVH1E5c4H7lY"))
    }

    @Test
    fun onlyAFileWithAnArtistIsSearchedFor() {
        assertTrue(PlaylistFiles.needsOwnCopy("spotify:local:::What+you+say:140"))
        assertFalse(PlaylistFiles.needsOwnCopy("spotify:local:Juice+WRLD:4:No+Hook:140"))
        assertFalse(PlaylistFiles.needsOwnCopy("spotify:track:6UelLqGlWMcVH1E5c4H7lY"))
    }

    @Test
    fun aFileOfThePhonesLibraryPlaysOnlyFromItself() {
        val own = file(1, "Airplanes", "Someone", 60).toSongsModel()
        assertTrue(PlaylistFiles.needsOwnCopy(own.url))
        assertEquals(own.url, savedPlaybackPath(RuntimeEnvironment.getApplication(), own, own.url))
    }

    @Test
    fun aRowKeepsItsPlaceInThePlaylistUnderItsAddress() {
        val address = "spotify:local:::What+you+say:140"
        assertEquals(address, PlaylistEdit.listedId(PlaylistFiles.songOf(address)!!))
        assertEquals("", PlaylistEdit.listedId(file(1, "Own", "Me", 60).toSongsModel()))
    }
}

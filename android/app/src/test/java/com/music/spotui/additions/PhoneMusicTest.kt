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
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.playlistedit.PlaylistEdit.toSong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** The music on the phone as an engine of the Add to this playlist page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneMusicTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val engine = PhoneMusic.engine(context)

    /** What was read of the library is kept for as long as the process runs, so it is read again for each test and for those that follow. */
    @Before
    @After
    fun readAgain() {
        LocalLibraryStore.outdated = true
    }

    /** Three songs in two folders, and a playlist of two of them in an order of its own. */
    private class MediaLibrary : ContentProvider() {
        private fun song(id: Long, title: String, artist: String, folder: String) =
            mapOf("_id" to id, "title" to title, "artist" to artist, "duration" to 140_300L, "date_added" to id, "_data" to "/storage/emulated/0/$folder/$title.mp3")

        private val songs = listOf(song(7, "Early Snow", "<unknown>", "Music"), song(8, "Night Train", "Mira", "Music"), song(9, "Salt: live", "Mira", "Download"))

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): MatrixCursor {
            val rows = when (uri.pathSegments.drop(2)) {
                listOf("playlists") -> listOf(mapOf("_id" to 3L, "name" to "Morning"))
                listOf("playlists", "3", "members") -> listOf(mapOf("audio_id" to 9L), mapOf("audio_id" to 7L), mapOf("audio_id" to 99L))
                else -> songs
            }
            return MatrixCursor(projection!!).apply { rows.forEach { row -> addRow(projection.map { row[it] }) } }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private fun allow() {
        shadowOf(context).grantPermissions(LocalLibraryStore.audioPermission())
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, MediaLibrary())
    }

    @Test
    fun withoutThePermissionItIsAskedAgainLater() = runBlocking {
        assertTrue(engine.shelf().isFailure)
        assertTrue(engine.search("snow").isFailure)
        allow()
        assertEquals(listOf("Early Snow"), engine.search("snow").getOrThrow().map { it.title })
    }

    @Test
    fun itShowsPlaylistsThenFoldersThenTheNewestSongs() = runBlocking {
        allow()
        val shelf = engine.shelf().getOrThrow()
        assertEquals(listOf("Morning" to "2 songs", "Download" to "1 song", "Music" to "2 songs"), shelf.lists.map { it.name to it.line })
        assertEquals("Recently added", shelf.songsTitle)
        assertEquals(listOf("Salt: live", "Night Train", "Early Snow"), shelf.songs.map { it.title })
        assertEquals("in the order of the playlist", listOf("Salt: live", "Early Snow"), engine.shelf(shelf.lists[0].id).getOrThrow().songs.map { it.title })
        assertEquals(listOf("Early Snow", "Night Train"), engine.shelf(shelf.lists[2].id).getOrThrow().songs.map { it.title })
    }

    @Test
    fun aSongIsNamedSoThatAPlaylistFindsItAgain() = runBlocking {
        allow()
        val (salt, _, snow) = engine.shelf().getOrThrow().songs
        assertEquals("spotify:local:Mira::Salt%3A+live:140", salt.address)
        assertEquals("a file without an artist", "spotify:local:::Early+Snow:140", snow.address)
        assertEquals("content://media/external/audio/media/9", PlaylistFiles.address(context, salt.toSong().url))
    }
}

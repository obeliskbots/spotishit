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

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.ui.navigation.SongPages
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.screens.LocalGroupScreen
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.util.ReflectionHelpers

/** The phone's own music as its media library names it, and a page whose files are gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalLibraryChangesTest {
    /** A media library with the [rows] title, artist, album and album number. */
    private class Files(private val rows: List<List<Any>>) : ContentProvider() {
        @Volatile
        var readings = 0

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            readings++
            val cursor = MatrixCursor(projection)
            rows.forEachIndexed { at, (title, artist, album, albumId) ->
                val row = cursor.newRow()
                row.add(MediaStore.Audio.Media._ID, at + 1L)
                row.add(MediaStore.Audio.Media.TITLE, title)
                row.add(MediaStore.Audio.Media.ARTIST, artist)
                row.add(MediaStore.Audio.Media.ALBUM, album)
                row.add(MediaStore.Audio.Media.ALBUM_ID, albumId)
                row.add(MediaStore.Audio.Media.DURATION, 180_000L)
                row.add(MediaStore.Audio.Media.DATE_ADDED, 1L)
                row.add(MediaStore.Audio.Media.DATA, "/sdcard/Music/$title.mp3")
                row.add(MediaStore.Audio.Media.TRACK, 0)
            }
            return cursor
        }
    }

    private val app: Application = RuntimeEnvironment.getApplication()

    @Before
    @After
    fun forgetTheLibrary() {
        val field = LocalLibraryStore::class.java.getDeclaredField("_snapshot").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(LocalLibraryStore) as MutableStateFlow<LocalLibrarySnapshot>).value = LocalLibrarySnapshot()
        // What a test read would count as the library of the test classes that follow it.
        ReflectionHelpers.setField(LocalLibraryStore, "read", false)
        // Each test has a content resolver of its own, which knows no observer yet.
        ReflectionHelpers.setField(LocalLibraryStore, "observerRegistered", false)
        ReflectionHelpers.setField(LocalLibraryStore, "nextReadAt", 0L)
        LocalLibraryStore.outdated = false
        inFront(false)
    }

    private fun inFront(shown: Boolean) = ReflectionHelpers.setStaticField(SpicyPerformance::class.java, "visible", shown)

    private fun library(vararg rows: List<Any>): Files {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        return Files(rows.toList()).also { ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, it) }
    }

    private fun fileChanges() {
        app.contentResolver.notifyChange(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun await(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done() && System.nanoTime() < end) Thread.sleep(10)
    }

    private fun read(): LocalLibrarySnapshot {
        LocalLibraryStore.refresh(app)
        repeat(100) {
            LocalLibraryStore.snapshot.value.let { if (it.hasPermission && !it.loading) return it }
            Thread.sleep(20)
        }
        error("the library was not read")
    }

    @Test
    fun anAlbumBelongsToTheArtistOfMostOfItsSongs() {
        library(
            listOf("Another One", "Ada feat. Guest", "First", 1L),
            listOf("Blue", "Ada", "First", 1L),
            listOf("Cold", "Ada", "First", 1L),
        )
        val album = read().albums.single()
        assertEquals("Ada", album.artist)
    }

    /** Now Playing led to an album or artist of the catalog that only had the same name. */
    @Test
    fun aSongOfThePhoneLeadsToItsOwnAlbum() {
        library(listOf("Blue", "Ada", "Odd names", 7L))
        val song = read().songs.single()
        val address = song.contentUri.toString()
        assertTrue(SongPages.isPhoneFile(address))
        assertEquals(localAlbumRoute(7L, "Odd names"), SongPages.album(address, "Odd names", "Ada", ""))
        assertNull(SongPages.album("content://media/external/audio/media/99", "Odd names", "Ada", ""))
        // "Playing from" names the album as well; a tap on it did nothing.
        assertEquals(localAlbumRoute(7L, "Odd names"), PlayerContextLink.phoneAlbum(song.toSongsModel(), "Odd names")?.last())
        assertNull(PlayerContextLink.phoneAlbum(song.toSongsModel(), "Recommended tracks"))
        assertEquals(albumRoute("Odd names", "Ada", id = "spotify:track:t1"), SongPages.album("blue ada", "Odd names", "Ada", "t1"))
        assertNull(SongPages.album("blue ada", "", "Ada", "t1"))
    }

    @Test
    fun nothingIsSaidToBeMissingBeforeTheMusicHasBeenRead() {
        assertFalse(LocalLibrarySnapshot(hasPermission = true, loading = true).nothingFound)
        library()
        assertTrue(read().nothingFound)
    }

    /** Each change had all music read again, also at night with the display off. */
    @Test
    fun whileTheAppIsHiddenChangesWait() {
        val files = library(listOf("Blue", "Ada", "First", 1L))
        read()
        assertEquals(1, files.readings)
        repeat(3) { fileChanges() }
        Thread.sleep(600)
        assertEquals(1, files.readings)
        inFront(true)
        LocalLibraryStore.ensureStarted(app)
        await { files.readings == 2 }
        assertEquals(2, files.readings)
        await { !LocalLibraryStore.outdated }
        LocalLibraryStore.ensureStarted(app)
        Thread.sleep(100)
        assertEquals("nothing changed since", 2, files.readings)
    }

    @Test
    fun aRowOfChangesIsReadTogetherAndToItsEnd() {
        val files = library(listOf("Blue", "Ada", "First", 1L))
        inFront(true)
        read()
        repeat(5) {
            fileChanges()
            Thread.sleep(50)
        }
        await { files.readings == 2 && !LocalLibraryStore.outdated }
        assertEquals(2, files.readings)
        fileChanges()
        await { files.readings == 3 }
        assertEquals(3, files.readings)
    }

    @Test
    fun aPageWhoseLastFileIsGoneCloses() {
        library()
        assertEquals("start", pageAfterOpening())
    }

    @Test
    fun aPageClosesWithoutThePermission() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertEquals("start", pageAfterOpening())
    }

    /** The page on screen a while after the page of an album that is not there was opened. */
    private fun pageAfterOpening(): String? {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        lateinit var navigation: NavHostController
        controller.get().setContent {
            navigation = rememberNavController()
            NavHost(navigation, "start") {
                composable("start") { Text("Library") }
                composable("album") { LocalGroupScreen(navigation, LocalGroup.Kind.ALBUM, LocalGroup.albumKey(1, "First")) }
            }
        }
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofMillis(100))
        navigation.navigate("album")
        repeat(20) {
            main.idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        return navigation.currentDestination?.route.also { controller.pause().stop().destroy() }
    }
}

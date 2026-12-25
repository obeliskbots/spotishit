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
package com.music.spotui.ui.viewmodel

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.LibraryShortcuts
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SnapshotEdits
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Backlog G6: the Library screen's view model drops what it holds for the account that was
 * signed in (rows, followed artists, local renames and removals) when another account signs in,
 * and loads again for the new one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryViewModelAccountTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource

    @Before
    fun setUp() {
        HomeCache.forgetCatalogForTest()
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
        Spotify.accessToken = null
        // No token can be minted, so nothing is asked of the network.
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(IllegalStateException("offline")) }
    }

    @After
    fun tearDown() {
        opened.clear()
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
    }

    /** The view models of the running test; they end with it, as a load of theirs would reach the next one. */
    private val opened = ViewModelStore()

    private fun library() = LibraryViewModel(AppRepository(Api(context))).also { opened.put("library", it) }

    private fun names(vm: LibraryViewModel): Map<String, String> =
        (vm.entries.value as? Response.Success)?.data.orEmpty().associate { it.spotifyId to it.name }

    /** Runs main-thread work until [condition] holds, failing after five seconds. */
    private fun awaitMain(message: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            assertTrue(message, System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun anAlbumComesBackWhenItsRemovalFailsAndWhenItIsSavedAgain() {
        SpotifySession.replaceSession(context, "cookie-library-a")
        val vm = library()
        awaitMain("the first answer is shown") { HomeCache.DOWNLOADS_ID in names(vm) }
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        val scope = HomeCache.scope(context)
        val album = LibraryEntry("album1", "Album", "Album", "", isPlaylist = false)
        assertTrue(HomeCache.publish(context, scope.key, scope.generation) { HomeCache.library = LibraryShortcuts.entries() })

        // Saved on the album's page: the open Library shows it without asking the account.
        assertTrue(SnapshotEdits.editLibrary(context, scope, added = "album1") { it + album })
        awaitMain("the saved album is listed") { "album1" in names(vm) }

        vm.removeEntryLocally("album1")
        assertFalse("album1" in names(vm))
        vm.restoreEntryLocally("album1")
        assertTrue("a removal the account did not take brings the row back", "album1" in names(vm))

        vm.removeEntryLocally("album1")
        SnapshotEdits.editLibrary(context, scope) { entries -> entries.filterNot { it.spotifyId == "album1" } }
        SnapshotEdits.editLibrary(context, scope, added = "album1") { it + album }
        awaitMain("the album saved again is listed") { "album1" in names(vm) }
        awaitMain("the stored list has it") {
            HomeCache.persistent(context).library(scope.key).orEmpty().any { it.spotifyId == "album1" }
        }
    }

    /** Play and "Add to queue" of an empty playlist said that its songs could not be loaded. */
    @Test
    fun aPlaylistWithoutSongsIsToldFromOneThatCannotBeRead() = runBlocking {
        SpotifySession.replaceSession(context, "cookie-library-a")
        val vm = library()
        val scope = HomeCache.scope(context)
        // The stored list, which also answers without a connection.
        assertTrue(HomeCache.persistent(context).savePlaylistSongs(scope.key, "empty", emptyList()))
        assertEquals(emptyList<SongsModel>(), vm.playlistSongs("empty"))
        assertNull(vm.playlistSongs("unread"))
    }

    @Test
    fun localChangesOfThePreviousAccountAreDroppedWhenAnotherSignsIn() {
        SpotifySession.replaceSession(context, "cookie-library-a")
        val vm = library()
        vm.renameEntryLocally(HomeCache.LIKED_SONGS_ID, "Renamed by A")
        vm.removeEntryLocally(HomeCache.DOWNLOADS_ID)
        awaitMain("account A's rename is shown") { names(vm)[HomeCache.LIKED_SONGS_ID] == "Renamed by A" }

        SpotifySession.replaceSession(context, "cookie-library-b")
        awaitMain("account B sees its own rows") {
            names(vm)[HomeCache.LIKED_SONGS_ID] == "Liked Songs" && HomeCache.DOWNLOADS_ID in names(vm)
        }
        // Loads that were running for account A do not bring its changes back.
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Liked Songs", names(vm)[HomeCache.LIKED_SONGS_ID])
        assertTrue(vm.followedArtists.value.isEmpty())
    }
}

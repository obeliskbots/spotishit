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

import android.app.Application
import com.metrolist.spotify.SpotifyFolders
import com.music.spotui.data.api.AddedOrder
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.library.FolderTree
import com.music.spotui.ui.screens.LibrarySortOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The car's own screens list the library as the listener arranged it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarArrangementTest {
    private val folders = FolderTree.build(
        listOf(
            "spotify:playlist:p1",
            SpotifyFolders.startUri("f1", "Road"),
            "spotify:playlist:p2",
            SpotifyFolders.startUri("f2", "Night"),
            "spotify:playlist:p3",
            SpotifyFolders.endUri("f2"),
            SpotifyFolders.endUri("f1"),
        ),
    )
    private val entries = listOf(
        LibraryEntry(HomeCache.LIKED_SONGS_ID, "Liked Songs", "", "", true),
        LibraryEntry(HomeCache.DOWNLOADS_ID, "Downloads", "", "", true),
        LibraryEntry("p1", "Zebra", "Playlist • Ana", "", true),
        LibraryEntry("a1", "Second", "Album • B", "", false, "B"),
        LibraryEntry("p2", "Motorway", "Playlist • Ana", "", true),
        LibraryEntry("p3", "Late", "Playlist • Ana", "", true),
        LibraryEntry("a2", "First", "Album • C", "", false, "C"),
    )

    @Test
    fun theLastAddedStandsFirst() {
        val places = listOf("p3", "p1", "p2", "a2", "a1", "one", "two").withIndex().associate { it.value to it.index }
        val added = CarArrangement(folders, LibrarySortOrder.ADDED, emptyList(), places)
        assertEquals("a folder stands where its newest playlist does", listOf("Road", "Zebra"), added.playlists(entries).map { it.title })
        assertEquals(listOf("First", "Second"), added.albums(entries).map { it.title })
        val followed = listOf("two", "new", "one").map { ArtistsModel(it, "", it) }
        assertEquals(listOf("new", "one", "two"), added.artists(followed).map { it.id })
        assertEquals(listOf("new", "one", "two"), arrangement(LibrarySortOrder.ALPHABETICAL).artists(followed).map { it.id })
    }

    /** The order is asked for only when the library holds something it does not know. */
    @Test
    fun theOrderIsReadAgainWhenSomethingWasAdded() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val usual = AddedOrder.read
        var asked = 0
        var answer: List<String>? = listOf("b", "a")
        AddedOrder.read = { asked++; answer }
        try {
            assertEquals(mapOf("b" to 0, "a" to 1), AddedOrder.places(context, listOf("a", "b")))
            AddedOrder.places(context, listOf("b", "a"))
            AddedOrder.places(context, listOf("a", "of this device"))
            AddedOrder.places(context, listOf("a", "of this device"))
            assertEquals(2, asked)

            answer = null
            assertEquals("without a connection", mapOf("b" to 0, "a" to 1), AddedOrder.places(context, listOf("c", "a", "b")))
            answer = listOf("c", "b", "a")
            assertEquals(0, AddedOrder.places(context, listOf("c", "a", "b"))["c"])
        } finally {
            AddedOrder.read = usual
        }
    }

    /** The car's screen asks again only for the lists it is told about. */
    @Test
    fun everyListThatFollowsTheOrderIsAskedForAgain() {
        assertEquals(emptyList<String>(), listOf(CarIds.PLAYLISTS, CarIds.ALBUMS, CarIds.ARTISTS) - CarIds.ARRANGED.toSet())
    }

    private fun arrangement(order: LibrarySortOrder, custom: List<String> = emptyList()) = CarArrangement(folders, order, custom)

    @Test
    fun foldersStandInForWhatTheyHold() {
        val recents = arrangement(LibrarySortOrder.RECENTS)
        assertEquals(listOf("Zebra", "Road"), recents.playlists(entries).map { it.title })
        assertEquals(setOf("Motorway", "Night"), recents.playlists(entries, "f1").map { it.title }.toSet())
        assertEquals(listOf("Late"), recents.playlists(entries, "f2").map { it.title })
        assertEquals(emptyList<String>(), recents.playlists(entries, "gone").map { it.title })
    }

    @Test
    fun whatWasPlayedLastComesFirstInRecents() {
        val played = mapOf("p3" to 2L, "p1" to 1L, "a2" to 3L, "two" to 4L)
        val recents = CarArrangement(folders, LibrarySortOrder.RECENTS, emptyList(), played = played)
        assertEquals("a folder counts as its playlist", listOf("Road", "Zebra"), recents.playlists(entries).map { it.title })
        assertEquals(listOf("Night", "Motorway"), recents.playlists(entries, "f1").map { it.title })
        assertEquals(listOf("First", "Second"), recents.albums(entries).map { it.title })
        assertEquals(listOf("two", "one"), recents.artists(listOf("one", "two").map { ArtistsModel(it, "", it) }).map { it.id })
    }

    @Test
    fun theChosenOrderIsFollowed() {
        val alphabetical = arrangement(LibrarySortOrder.ALPHABETICAL)
        assertEquals(listOf("Road", "Zebra"), alphabetical.playlists(entries).map { it.title })
        assertEquals(listOf("First", "Second"), alphabetical.albums(entries).map { it.title })
        assertEquals(listOf("Second", "First"), arrangement(LibrarySortOrder.RECENTS).albums(entries).map { it.title })
        assertEquals(listOf("Road", "Zebra"), arrangement(LibrarySortOrder.CUSTOM, listOf("folder:f1", "entry:p1")).playlists(entries).map { it.title })
    }
}

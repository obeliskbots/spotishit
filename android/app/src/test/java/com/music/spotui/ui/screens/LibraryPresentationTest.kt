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

package com.music.spotui.ui.screens

import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.library.FolderTree
import com.music.spotui.library.LibraryFolder
import com.metrolist.spotify.SpotifyFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks the Library row rules against the behaviour of the shipped
 * `LibraryPresentationKt` (v1.8.737): filter, owner restriction, search,
 * pinned shortcuts, sort orders and stable keys.
 */
class LibraryPresentationTest {

    private fun playlist(id: String, name: String, subtitle: String, artists: String = "") =
        LibraryEntry(id, name, subtitle, "", isPlaylist = true, artists = artists)

    private fun album(id: String, name: String, subtitle: String, artists: String = "") =
        LibraryEntry(id, name, subtitle, "", isPlaylist = false, artists = artists)

    private fun artist(name: String, id: String = "") = ArtistsModel(name, "", id)

    private val liked = playlist("liked-songs", "Liked Songs", "Playlist • You")
    private val downloads = playlist("downloaded-offline", "Downloads", "Playlist • You")

    private fun titles(items: List<LibraryUiItem>): List<String> = items.map { it.title }

    @Test
    fun labelsMatchShippedText() {
        assertEquals(listOf("All", "Playlists", "Albums", "Artists", "Podcasts", "Downloaded", "Local"), LibraryFilter.entries.map { it.label })
        assertEquals(listOf("Recents", "Recently added", "Recently updated", "Alphabetical", "Creator", "Custom order"), LibrarySortOrder.entries.map { it.label })
        assertEquals(listOf("All playlists", "By you", "By Spotify", "Folders"), PlaylistOwnerFilter.entries.map { it.label })
    }

    @Test
    fun allFilterShowsEntriesAlbumsAndArtists() {
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"), album("a1", "Album", "Band"))

        val items = buildLibraryUiItems(entries, listOf(artist("Band", "artist-1")), LibraryFilter.ALL, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Mix", "Album", "Band"), titles(items))
    }

    @Test
    fun playlistsFilterKeepsOnlyPlaylistsWithoutArtistsOrHistory() {
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"), album("a1", "Album", "Band"))

        val items = buildLibraryUiItems(entries, listOf(artist("Band")), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Mix"), titles(items))
    }

    @Test
    fun downloadedFilterKeepsWhatIsOnThePhone() {
        val entries = listOf(liked, downloads, playlist("p1", "Mix", "Playlist • Ana"), playlist("p2", "Away", "Playlist • Ana"), album("a1", "Album", "Band"))
        val tree = FolderTree.build(listOf(SpotifyFolders.startUri("f1", "Folder"), "spotify:playlist:p1", SpotifyFolders.endUri("f1")))

        val items = buildLibraryUiItems(entries, listOf(artist("Band")), LibraryFilter.DOWNLOADED, "", LibrarySortOrder.RECENTS, tree = tree, downloaded = setOf("p1", "a1"))

        assertEquals(listOf("Downloads", "Mix", "Album"), titles(items))
        // A list counts once all of its songs are there, and not while nothing is known of them.
        assertEquals(setOf("whole"), wholeLists(mapOf("whole" to listOf("1", "2"), "part" to listOf("1", "3"), "unknown" to emptyList()), setOf("1", "2")))
    }

    @Test
    fun albumsFilterKeepsOnlyAlbums() {
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"), album("a1", "Album", "Band"))

        val items = buildLibraryUiItems(entries, listOf(artist("Band")), LibraryFilter.ALBUMS, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Album"), titles(items))
    }

    @Test
    fun artistsFilterKeepsOnlyArtists() {
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"))
        val artists = listOf(artist("Band"), artist("Other"))

        val items = buildLibraryUiItems(entries, artists, LibraryFilter.ARTISTS, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Band", "Other"), titles(items))
        assertTrue(items.all { it is LibraryUiItem.Artist })
    }

    @Test
    fun pinnedShortcutsStayFirstInInputOrderForAutomaticSorts() {
        val entries = listOf(
            playlist("z", "Zebra", "Playlist • Ana"),
            downloads,
            liked,
            playlist("a", "Apple", "Playlist • Ben"),
        )
        for (order in LibrarySortOrder.entries.filterNot { it == LibrarySortOrder.CUSTOM }) {
            val items = buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "", order)
            assertEquals("order $order", listOf("Downloads", "Liked Songs"), titles(items).take(2))
            assertFalse("order $order", items.drop(2).any { isPinnedShortcut(it) })
        }
    }

    @Test
    fun filteredReorderKeepsHiddenSlotsAndIncludesNewRows() {
        val playlist = "entry:p1"
        val unavailable = "artist:hidden"
        val likedSongs = LibraryUiItem.Entry(liked).stableKey
        val downloaded = LibraryUiItem.Entry(downloads).stableKey
        val saved = listOf(likedSongs, unavailable, playlist)
        val visible = listOf(likedSongs, playlist, downloaded)
        assertEquals(
            listOf(downloaded, unavailable, likedSongs, playlist),
            moveLibraryItem(saved, visible, downloaded, likedSongs),
        )
    }

    /** Before the Library had folders, the listener's own order named each playlist. */
    @Test
    fun aFolderStandsWhereItsFirstPlaylistStoodInAnOrderFromBeforeFolders() {
        fun entry(id: String) = LibraryUiItem.Entry(playlist(id, id, "Playlist • Ana"))
        val folder = LibraryUiItem.Folder(LibraryFolder("f", "Folder", null, listOf("p4", "p2"), emptyList()))
        val empty = LibraryUiItem.Folder(LibraryFolder("g", "Empty", null, emptyList(), emptyList()))
        val items = listOf(entry("p3"), folder, empty, entry("p1"))
        val saved = listOf("p1", "p2", "p3", "p4").map { entry(it).stableKey }

        assertEquals(listOf("p1", "Folder", "p3", "Empty"), titles(orderLibraryItems(items, saved)))
        // Once the listener has moved the folder itself, its own place counts.
        assertEquals(listOf("p1", "p3", "Folder", "Empty"), titles(orderLibraryItems(items, saved + folder.stableKey)))
    }

    @Test
    fun customOrderCanPlaceAnUnpinnedPlaylistBeforeAShortcut() {
        val likedItem = LibraryUiItem.Entry(liked)
        val mix = LibraryUiItem.Entry(playlist("p1", "Mix", "Playlist • Ana"))
        val newcomer = LibraryUiItem.Entry(downloads)
        val items = listOf(likedItem, newcomer, mix)

        assertEquals(listOf(mix, likedItem, newcomer), orderLibraryItems(items, listOf(mix.stableKey, likedItem.stableKey)))
        assertEquals(items, orderLibraryItems(items, emptyList()))
    }

    @Test
    fun pinnedShortcutsKeepInputOrderBeforeSortedEntries() {
        val entries = listOf(downloads, liked, playlist("a", "Apple", "Playlist • Ben"))

        val items = buildLibraryUiItems(entries, emptyList(), LibraryFilter.ALL, "", LibrarySortOrder.ALPHABETICAL)

        assertEquals(listOf("Downloads", "Liked Songs", "Apple"), titles(items))
    }

    @Test
    fun searchingForHistoryDoesNotReturnABuiltInShortcut() {
        val items = buildLibraryUiItems(listOf(liked), emptyList(), LibraryFilter.ALL, "listening history", LibrarySortOrder.RECENTS)
        assertTrue(items.isEmpty())
    }

    @Test
    fun blankQueryMatchesEveryRowAndQueryIsTrimmed() {
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"))

        assertEquals(listOf("Mix"), titles(buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "   ", LibrarySortOrder.RECENTS)))
        assertEquals(listOf("Mix"), titles(buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "  mix ", LibrarySortOrder.RECENTS)))
    }

    @Test
    fun searchMatchesTitleSubtitleAndEntryArtistsIgnoringCase() {
        val entries = listOf(
            playlist("p1", "Road Trip", "Playlist • Ana"),
            album("a1", "Night", "Album • Ben", artists = "Cleo, Dana"),
            album("a2", "Quiet", "Album • Eli"),
        )

        assertEquals(listOf("Road Trip"), titles(buildLibraryUiItems(entries, emptyList(), LibraryFilter.ALL, "ROAD", LibrarySortOrder.RECENTS)))
        // "ana" is in the playlist subtitle and in the album's artist string.
        assertEquals(listOf("Road Trip", "Night"), titles(buildLibraryUiItems(entries, emptyList(), LibraryFilter.ALL, "ana", LibrarySortOrder.RECENTS)))
        assertEquals(listOf("Night"), titles(buildLibraryUiItems(entries, emptyList(), LibraryFilter.ALL, "dana", LibrarySortOrder.RECENTS)))
    }

    @Test
    fun artistRowsMatchOnTheArtistSubtitleWord() {
        val artists = listOf(artist("Band"), artist("Other"))

        val items = buildLibraryUiItems(emptyList(), artists, LibraryFilter.ALL, "artist", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Band", "Other"), titles(items))
    }

    @Test
    fun ownerFilterIsIgnoredUnderTheAllFilter() {
        val entries = listOf(
            playlist("p1", "Mine", "Playlist • Alice"),
            playlist("p2", "Theirs", "Playlist • Bob"),
        )

        val items = buildLibraryUiItems(
            entries, emptyList(), LibraryFilter.ALL, "", LibrarySortOrder.RECENTS,
            playlistOwnerFilter = PlaylistOwnerFilter.BY_YOU, accountName = "alice",
        )

        assertEquals(listOf("Mine", "Theirs"), titles(items))
    }

    @Test
    fun ownerFilterAppliesUnderThePlaylistsFilter() {
        val entries = listOf(
            playlist("p1", "Mine", "Playlist • Alice"),
            playlist("p2", "Theirs", "Playlist • Bob"),
        )

        val items = buildLibraryUiItems(
            entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS,
            playlistOwnerFilter = PlaylistOwnerFilter.BY_YOU, accountName = "alice",
        )

        assertEquals(listOf("Mine"), titles(items))
    }

    @Test
    fun byYouMatchesOwnerCaseInsensitivelyAndNeedsAnAccountName() {
        val entries = listOf(
            playlist("p1", "Exact", "Playlist • ALICE"),
            playlist("p2", "Partial", "Playlist • Alice Cooper"),
            playlist("p3", "Other", "Playlist • Bob"),
            liked,
        )

        val byAlice = buildLibraryUiItems(
            entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS,
            playlistOwnerFilter = PlaylistOwnerFilter.BY_YOU, accountName = "alice",
        )
        assertEquals(listOf("Liked Songs", "Exact", "Partial"), titles(byAlice))

        val blankAccount = buildLibraryUiItems(
            entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS,
            playlistOwnerFilter = PlaylistOwnerFilter.BY_YOU, accountName = "  ",
        )
        assertEquals(listOf("Liked Songs"), titles(blankAccount))
    }

    @Test
    fun bySpotifyMatchesOwnerNameOrMadeForSubtitle() {
        val entries = listOf(
            playlist("p1", "Discover", "Playlist • Spotify"),
            playlist("p2", "Daily", "Playlist • Made for Ana"),
            playlist("p3", "Mine", "Playlist • Ana"),
        )

        val items = buildLibraryUiItems(
            entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS,
            playlistOwnerFilter = PlaylistOwnerFilter.BY_SPOTIFY,
        )

        assertEquals(listOf("Discover", "Daily"), titles(items))
    }

    @Test
    fun alphabeticalSortsRestByLowercasedTitleWithArtistsIncluded() {
        val entries = listOf(
            playlist("p1", "banana", "Playlist • A"),
            playlist("p2", "Apple", "Playlist • A"),
            playlist("p3", "cherry", "Playlist • A"),
        )

        val items = buildLibraryUiItems(entries, listOf(artist("Berry")), LibraryFilter.ALL, "", LibrarySortOrder.ALPHABETICAL)

        assertEquals(listOf("Apple", "banana", "Berry", "cherry"), titles(items))
    }

    @Test
    fun recentsKeepsSuppliedOrder() {
        val entries = listOf(
            playlist("p1", "Zed", "Playlist • A"),
            playlist("p2", "Amy", "Playlist • B"),
        )

        val items = buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Zed", "Amy"), titles(items))
    }

    @Test
    fun creatorSortsByOwnerThenTitleAndArtistsByName() {
        val entries = listOf(
            playlist("p1", "Zed", "Playlist • Carol"),
            playlist("p2", "Amy", "Playlist • Bob"),
            playlist("p3", "Bea", "Playlist • Bob"),
            playlist("p4", "Plain", "No separator here"),
        )

        val items = buildLibraryUiItems(entries, listOf(artist("alan")), LibraryFilter.ALL, "", LibrarySortOrder.CREATOR)

        // Keys: "alan" (artist name), "bob" (Amy, Bea), "carol" (Zed), "no separator here" (whole subtitle).
        assertEquals(listOf("alan", "Amy", "Bea", "Zed", "Plain"), titles(items))
    }

    @Test
    fun creatorKeyUsesTextAfterBulletOrWholeSubtitle() {
        val entries = listOf(
            playlist("p1", "One", "Playlist • Zoe"),
            playlist("p2", "Two", "Ann"),
        )

        val items = buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "", LibrarySortOrder.CREATOR)

        assertEquals(listOf("Two", "One"), titles(items))
    }

    @Test
    fun isPinnedShortcutOnlyForLikedAndDownloads() {
        assertTrue(isPinnedShortcut(LibraryUiItem.Entry(liked)))
        assertTrue(isPinnedShortcut(LibraryUiItem.Entry(downloads)))
        assertFalse(isPinnedShortcut(LibraryUiItem.Entry(playlist("x", "X", "Y"))))
        assertFalse(isPinnedShortcut(LibraryUiItem.Artist(artist("A"))))
    }

    @Test
    fun stableKeysFollowShippedFormat() {
        assertEquals("entry:liked-songs", LibraryUiItem.Entry(liked).stableKey)
        assertEquals("artist:artist-1", LibraryUiItem.Artist(artist("Band", "artist-1")).stableKey)
        assertEquals("artist:Band", LibraryUiItem.Artist(artist("Band", "")).stableKey)
        assertEquals("artist:Band", LibraryUiItem.Artist(artist("Band", "   ")).stableKey)
    }

    @Test
    fun rowTextMatchesShippedStrings() {
        val entry = LibraryUiItem.Entry(playlist("p1", "Mix", "Playlist • Ana"))
        assertEquals("Mix", entry.title)
        assertEquals("Playlist • Ana", entry.subtitle)

        val artistRow = LibraryUiItem.Artist(artist("Band"))
        assertEquals("Band", artistRow.title)
        assertEquals("Artist", artistRow.subtitle)
    }

    @Test
    fun emptyInputsGiveEmptyOutput() {
        assertTrue(buildLibraryUiItems(emptyList(), emptyList(), LibraryFilter.ARTISTS, "", LibrarySortOrder.CREATOR).isEmpty())
    }

    @Test
    fun aNewPlaylistIsNumberedAfterTheListenersOwn() {
        val entries = listOf(
            playlist("liked-songs", "Liked Songs", ""), playlist("downloaded-offline", "Downloaded", ""), playlist("cached-offline", "Cached", ""),
            playlist("p1", "Mix", "Playlist • Ana"), album("a1", "Album", "Band"),
        )
        assertEquals(listOf("Mix"), playlistNames(entries))
        assertEquals("My playlist #2", com.music.spotui.ui.create.CreateFlow.suggestedName(playlistNames(entries)))
    }

    @Test
    fun repeatedEntriesAndArtistsAreListedOnce() {
        // A library read across shifting pages can name the same playlist twice, and artists
        // without an id are keyed by name.
        val entries = listOf(playlist("p1", "Mix", "Playlist • Ana"), album("a1", "Album", "Band"), playlist("p1", "Mix", "Playlist • Ana"))
        val artists = listOf(artist("Band"), artist("Band"))

        val items = buildLibraryUiItems(entries, artists, LibraryFilter.ALL, "", LibrarySortOrder.RECENTS)

        assertEquals(listOf("Mix", "Album", "Band"), titles(items))
        assertEquals(items.size, items.map { it.stableKey }.toSet().size)
    }
}

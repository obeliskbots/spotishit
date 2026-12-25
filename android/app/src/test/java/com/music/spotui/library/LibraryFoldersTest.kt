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
package com.music.spotui.library

import com.metrolist.spotify.SpotifyFolders
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.ui.screens.LibraryFilter
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.Offered
import com.music.spotui.ui.screens.PlaylistOwnerFilter
import com.music.spotui.ui.screens.buildFolderUiItems
import com.music.spotui.ui.screens.buildLibraryUiItems
import com.music.spotui.ui.screens.moveTargets
import com.music.spotui.ui.screens.offered
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Library's folders: reading the account's list, changing it, and the rows it makes. */
class LibraryFoldersTest {

    private val outer = "aaaaaaaaaaaaaaaa"
    private val inner = "bbbbbbbbbbbbbbbb"
    private val empty = "cccccccccccccccc"

    private fun pl(id: String) = "spotify:playlist:$id"

    /** one, Outer(two, Inner(three)), four, Empty() */
    private val list = listOf(
        pl("one"),
        SpotifyFolders.startUri(outer, "Outer mix: 1"),
        pl("two"),
        SpotifyFolders.startUri(inner, "Inner"),
        "spotify:user:somebody:playlist:three",
        SpotifyFolders.endUri(inner),
        SpotifyFolders.endUri(outer),
        pl("four"),
        SpotifyFolders.startUri(empty, "Empty"),
        SpotifyFolders.endUri(empty),
    )
    private val tree = FolderTree.build(list)

    private fun entry(id: String, name: String = id, owner: String = "Ana") =
        LibraryEntry(id, name, "Playlist • $owner", "", isPlaylist = true, artists = "")

    private fun rows(entries: List<LibraryEntry>, tree: FolderTree = this.tree, query: String = "", filter: LibraryFilter = LibraryFilter.PLAYLISTS, owner: PlaylistOwnerFilter = PlaylistOwnerFilter.ALL, fresh: Set<String> = emptySet(), hidden: Set<String> = emptySet()) =
        buildLibraryUiItems(entries, emptyList(), filter, query, LibrarySortOrder.RECENTS, owner, "Ana", tree, fresh, hidden)

    @Test
    fun anItemWithoutAnAddressKeepsItsPlace() {
        val items = listOf("""{"uri":"${pl("one")}"}""", "{}") + list.drop(1).map { """{"uri":"$it"}""" }
        val read = SpotifyFolders.parse("""{"revision":"r","contents":{"items":[${items.joinToString(",")}]}}""")!!
        // The positions name the items the service has, so a deleted folder takes only its own playlists.
        assertEquals(2..7, SpotifyFolders.range(read.uris, outer))
        assertEquals(tree.folders, FolderTree.build(read.uris).folders)
    }

    @Test
    fun readsNestedFoldersAndNames() {
        assertEquals(listOf("Outer mix: 1", "Inner", "Empty"), tree.folders.map { it.name })
        assertEquals(listOf("two"), tree.folder(outer)?.playlists)
        assertEquals(listOf(inner), tree.folder(outer)?.folders)
        assertEquals(outer, tree.folder(inner)?.parent)
        assertEquals(inner, tree.folderOf("three")?.id)
        assertNull(tree.folderOf("one"))
        assertEquals(setOf("two", "three"), tree.playlistsIn(outer))
    }

    @Test
    fun aStartWithoutAnEndLeavesItsPlaylistsWhereTheyAre() {
        val broken = FolderTree.build(listOf(SpotifyFolders.startUri(outer, "Broken"), pl("one")))
        assertTrue(broken.folders.isEmpty())
        assertNull(broken.folderOf("one"))
    }

    @Test
    fun changesKeepTheListWhole() {
        val moved = FolderTree.build(FolderTree.movedPlaylist(list, pl("one"), inner))
        assertEquals(listOf("one", "three"), moved.folder(inner)?.playlists)
        val out = FolderTree.build(FolderTree.movedPlaylist(list, pl("two"), null))
        assertNull(out.folderOf("two"))
        val renamed = FolderTree.build(FolderTree.renamed(list, inner, "New name"))
        assertEquals("New name", renamed.folder(inner)?.name)
        val dissolved = FolderTree.build(FolderTree.dissolved(list, inner))
        assertEquals(listOf("two", "three"), dissolved.folder(outer)?.playlists)
        val deleted = FolderTree.build(FolderTree.deleted(list, outer))
        assertEquals(listOf("Empty"), deleted.folders.map { it.name })
        assertNull(deleted.folderOf("three"))
        val nested = FolderTree.build(FolderTree.movedFolder(list, outer, empty))
        assertEquals(empty, nested.folder(outer)?.parent)
        assertEquals(outer, nested.folder(inner)?.parent)
        // A folder cannot go inside itself.
        assertEquals(list, FolderTree.movedFolder(list, outer, inner))
    }

    @Test
    fun aFolderStandsWhereItsFirstPlaylistWouldBe() {
        val entries = listOf(entry("four"), entry("three"), entry("one"), entry("two"))
        assertEquals(listOf("four", "Outer mix: 1", "one", "Empty"), rows(entries).map { it.title })
        // A folder made in this session comes first while it is empty.
        assertEquals("Empty", rows(entries, fresh = setOf(empty)).first().title)
    }

    @Test
    fun ownerFiltersAndSearchesLookInsideFolders() {
        val entries = listOf(entry("one"), entry("three"), entry("two", owner = "Spotify"))
        assertEquals(listOf("one", "three"), rows(entries, owner = PlaylistOwnerFilter.BY_YOU).map { it.title })
        assertEquals(listOf("three"), rows(entries, query = "thr").map { it.title })
        assertEquals(listOf("Inner"), rows(entries, query = "inn").map { it.title })
        assertEquals(listOf("Outer mix: 1", "Empty"), rows(entries, owner = PlaylistOwnerFilter.FOLDERS).map { it.title })
    }

    @Test
    fun playlistsDeletedWithTheirFolderAreHiddenAtOnce() {
        val left = FolderTree.build(FolderTree.deleted(list, outer))
        val entries = listOf(entry("one"), entry("two"), entry("three"))
        assertEquals(listOf("one", "Empty"), rows(entries, left, hidden = setOf("two", "three")).map { it.title })
    }

    @Test
    fun aFolderPageListsItsOwnRowsAndThenMissingPlaylists() {
        val entries = listOf(entry("three"), entry("one"))
        val page = buildFolderUiItems(entries, tree, outer, LibrarySortOrder.RECENTS, loaded = true)
        assertEquals(listOf("folder:$inner", "missing:two"), page.map { it.stableKey })
        assertEquals(1, buildFolderUiItems(entries, tree, outer, LibrarySortOrder.RECENTS, loaded = false).size)
        assertTrue(buildFolderUiItems(entries, tree, "gone", LibrarySortOrder.RECENTS, loaded = true).isEmpty())
        assertTrue(page.first() is LibraryUiItem.Folder)
    }

    @Test
    fun aDeletedPlaylistLeavesItsFolder() {
        val after = FolderTree.build(FolderTree.withoutPlaylist(list, "two"))
        assertEquals(null, after.folderOf("two"))
        assertEquals(tree.folders.map { it.id }, after.folders.map { it.id })
        assertEquals(list.size - 1, after.uris.size)
    }

    @Test
    fun aFolderCannotMoveIntoItself() {
        assertEquals(listOf("Empty"), moveTargets(tree, null, outer).map { it.first.name })
        assertEquals(listOf("Outer mix: 1" to 0, "Empty" to 0), moveTargets(tree, inner, null).map { it.first.name to it.second })
        assertEquals(1, moveTargets(tree, null, null).first { it.first.id == inner }.second)
    }

    @Test
    fun theSaveSheetShowsFoldersAndOpensThem() {
        val choices = listOf("four", "three", "two", "one").map { PlaylistPicker.Choice(it, it, "", 1) }
        val ofOthers = listOf("theirs", "thrill").map { PlaylistPicker.Choice(it, it, "", 1, kept = true) }
        fun shown(listed: Set<String> = emptySet(), needle: String = "", folder: String? = null, all: Boolean = false, opened: Boolean = false) =
            offered(if (all) ofOthers + choices else choices, listed, needle, tree, tree.folder(folder), opened).map {
                when (it) {
                    is Offered.Playlist -> it.choice.id
                    is Offered.Folder -> "[" + it.folder.name + "]"
                    is Offered.OfOthers -> "others: " + it.count
                }
            }
        assertEquals(listOf("four", "[Outer mix: 1]", "one"), shown())
        assertEquals(listOf("[Inner]", "two"), shown(folder = outer))
        assertEquals(listOf("three"), shown(folder = inner))
        assertEquals(listOf("three"), shown(needle = "THR"))
        assertEquals(listOf("[Outer mix: 1]", "one"), shown(listed = setOf("four")))
        // The playlists of others stand behind one row at the end, and after the own ones in a search.
        assertEquals(listOf("four", "[Outer mix: 1]", "one", "others: 2"), shown(all = true))
        assertEquals(listOf("theirs", "thrill"), shown(all = true, opened = true))
        assertEquals(listOf("[Inner]", "two"), shown(all = true, folder = outer))
        assertEquals(listOf("three", "thrill"), shown(all = true, needle = "THR"))
    }
}

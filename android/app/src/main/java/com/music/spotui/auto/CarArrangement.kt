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

import android.content.Context
import com.music.spotui.data.api.AddedOrder
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.library.FolderTree
import com.music.spotui.library.LibraryFolders
import com.music.spotui.library.LibraryRecents
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.buildFolderUiItems
import com.music.spotui.ui.screens.foldLibrary
import com.music.spotui.ui.screens.lastPlays
import com.music.spotui.ui.screens.orderLibraryItems
import com.music.spotui.ui.screens.sortedRows
import com.music.spotui.ui.smart.with
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ids of the library that are no playlists of their own in the car. */
private val NOT_PLAYLISTS = setOf(
    HomeCache.LIKED_SONGS_ID,
    HomeCache.DOWNLOADS_ID,
    HomeCache.CACHED_ID,
    HomeCache.DRIVE_ID,
)

/** How the listener arranged Your Library: the folders and the order, which the car's own screens follow. */
internal class CarArrangement(
    val folders: FolderTree,
    val order: LibrarySortOrder,
    val customOrder: List<String>,
    /** The place of each id when the last added stands first; empty for the other orders. */
    private val added: Map<String, Int> = emptyMap(),
    /** When each id was last played, for the order Recents. */
    private val played: Map<String, Long> = emptyMap(),
) {
    private val lastPlay = lastPlays(played, folders)

    /** The playlists and folders directly in the folder [parent], or those at the top level when it is null. */
    fun playlists(entries: List<LibraryEntry>, parent: String? = null): List<LibraryUiItem> {
        val playlists = newest(entries.filter { it.isPlaylist && it.spotifyId !in NOT_PLAYLISTS }) { it.spotifyId }
        val rows = if (parent == null) {
            sortedRows(foldLibrary(playlists.map { LibraryUiItem.Entry(it) }, folders, null).distinctBy { it.stableKey }, order, lastPlay)
        } else {
            buildFolderUiItems(playlists, folders, parent, order, loaded = false, played = played)
        }
        return ordered(rows)
    }

    /** The albums of [entries]. */
    fun albums(entries: List<LibraryEntry>): List<LibraryUiItem> =
        ordered(sortedRows(newest(entries.filter { !it.isPlaylist }) { it.spotifyId }.map { LibraryUiItem.Entry(it) }, order, lastPlay))

    /** The followed [artists]. */
    fun artists(artists: List<ArtistsModel>): List<ArtistsModel> = when (order) {
        LibrarySortOrder.ALPHABETICAL, LibrarySortOrder.CREATOR -> artists.sortedBy { it.name.lowercase(Locale.ROOT) }
        LibrarySortOrder.RECENTS -> artists.sortedByDescending { played[it.id] ?: 0L }
        else -> newest(artists) { it.id }
    }

    /** [items] with the last added first. What has no place yet was added just now. */
    private fun <T> newest(items: List<T>, id: (T) -> String): List<T> =
        if (added.isEmpty()) items else items.sortedBy { added[id(it)] ?: -1 }

    private fun ordered(rows: List<LibraryUiItem>): List<LibraryUiItem> =
        if (order == LibrarySortOrder.CUSTOM) orderLibraryItems(rows, customOrder) else rows

    companion object {
        /** The lists of the car whose rows change with the sign-in, the folders and the order. */
        suspend fun lists(context: Context): List<String> = CarIds.ARRANGED + withContext(Dispatchers.IO) {
            LibraryFolders.load(context).with(SmartPlaylists.all(context)).folders.map { CarIds.folder(it.id) }
        }

        /** The arrangement as it is now for what has one of [ids]. Reads files, so not on the main thread. */
        suspend fun load(context: Context, ids: List<String> = emptyList()): CarArrangement {
            val stored = getLibrarySortOrder(context)
            val order = LibrarySortOrder.entries.firstOrNull { it.name == stored } ?: LibrarySortOrder.RECENTS
            return CarArrangement(
                folders = LibraryFolders.load(context).with(SmartPlaylists.all(context)),
                order = order,
                customOrder = getLibraryCustomOrder(context),
                added = if (order == LibrarySortOrder.ADDED && ids.isNotEmpty()) AddedOrder.places(context, ids - NOT_PLAYLISTS) else emptyMap(),
                played = LibraryRecents.times(context),
            )
        }
    }
}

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

import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.dj.DjUi
import com.music.spotui.library.FindText
import com.music.spotui.library.FolderTree
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.Lang
import java.util.Locale

/** The entries the app adds itself: Liked Songs, Downloaded, Cached and Google Drive. */
private val SHORTCUTS = setOf(
    HomeCache.LIKED_SONGS_ID,
    HomeCache.DOWNLOADS_ID,
    HomeCache.CACHED_ID,
    HomeCache.DRIVE_ID,
)

/** What "Your Episodes" holds, in place of the name of the account it belongs to. */
private const val SAVED_EPISODES = "Saved & downloaded episodes"

/** Separator between the item kind and the owner in playlist subtitles. */
private const val SUBTITLE_SEPARATOR = '•'

/**
 * Builds the rows of "Your Library" from the saved entries and followed artists.
 *
 * Pins are shown first in the saved order. Until that order is edited, pinned
 * shortcuts come before manually pinned rows. The DJ follows when unpinned and
 * visible under [LibraryFilter.ALL]. The remaining entries
 * and artists come last, sorted by [sortOrder]. [query] is trimmed, and a blank
 * query matches every row. [filter] selects the entry kinds. [playlistOwnerFilter]
 * and [accountName] restrict playlists only under [LibraryFilter.PLAYLISTS]; the
 * owner restriction is ignored under [LibraryFilter.ALL], as in the shipped build.
 * Artists appear only for [LibraryFilter.ALL] and [LibraryFilter.ARTISTS]. [podcasts] are the rows of
 * [podcastRows] in the order they are to be shown in; [LibraryFilter.PODCASTS] shows them below "Your
 * Episodes", [LibraryFilter.ALL] among the other entries.
 *
 * [LibraryFilter.DOWNLOADED] shows the entries whose ids are [downloaded] and the list of all downloaded songs.
 *
 * The folders of [tree] stand in for the playlists they hold ([foldLibrary]) while playlists are
 * shown without an owner restriction or a query. A query looks in every folder and lists the
 * folders whose names match. [freshFolders] are the folders made in this session, and [hidden] the
 * playlists that are being deleted together with their folder. [played] has the last play of an item by
 * its id, which [LibrarySortOrder.RECENTS] follows; what was never played keeps the given order below.
 */
fun buildLibraryUiItems(
    entries: List<LibraryEntry>,
    artists: List<ArtistsModel>,
    filter: LibraryFilter,
    query: String,
    sortOrder: LibrarySortOrder,
    playlistOwnerFilter: PlaylistOwnerFilter = PlaylistOwnerFilter.ALL,
    accountName: String = "",
    tree: FolderTree = FolderTree.EMPTY,
    freshFolders: Set<String> = emptySet(),
    hidden: Set<String> = emptySet(),
    podcasts: List<LibraryUiItem> = emptyList(),
    downloaded: Set<String> = emptySet(),
    played: Map<String, Long> = emptyMap(),
): List<LibraryUiItem> {
    val lastPlay = lastPlays(played, tree, freshFolders)
    val trimmedQuery = query.trim()
    if (filter == LibraryFilter.PODCASTS) {
        val saved = entries.filter { SavedEpisodes.isList(it.spotifyId) }.map { LibraryUiItem.Entry(it, Lang.t(SAVED_EPISODES)) }
        val (pinned, rest) = (saved + podcasts).filter { matches(it, trimmedQuery) }.distinctBy { it.stableKey }.partition(::isPinnedItem)
        return pinned.sortedBy { LibraryPins.pinned.indexOf(it.stableKey) } + rest
    }
    if (filter == LibraryFilter.PLAYLISTS && playlistOwnerFilter == PlaylistOwnerFilter.FOLDERS) {
        val folders = (if (trimmedQuery.isBlank()) foldLibrary(entries.map { LibraryUiItem.Entry(it) }, tree, null, freshFolders) else tree.folders.map { LibraryUiItem.Folder(it) })
            .filterIsInstance<LibraryUiItem.Folder>()
            .filter { matches(it, trimmedQuery) }
        val (pinned, rest) = folders.partition(::isPinnedItem)
        return pinned + sortedRows(rest, sortOrder, lastPlay)
    }

    val matching: List<LibraryUiItem.Entry> = entries
        .asSequence()
        .filterNot { it.isPlaylist && it.spotifyId in hidden }
        .filter { entry ->
            when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.PLAYLISTS -> entry.isPlaylist &&
                    matchesOwnerFilter(entry, playlistOwnerFilter, accountName)
                LibraryFilter.ALBUMS -> !entry.isPlaylist
                LibraryFilter.ARTISTS -> false
                LibraryFilter.PODCASTS -> false
                LibraryFilter.DOWNLOADED -> entry.spotifyId in downloaded || entry.spotifyId == HomeCache.DOWNLOADS_ID
                LibraryFilter.ON_THIS_PHONE -> false
            }
        }
        .map { if (SavedEpisodes.isList(it.spotifyId)) LibraryUiItem.Entry(it, Lang.t("Playlist") + " • " + Lang.t(SAVED_EPISODES)) else LibraryUiItem.Entry(it) }
        .filter { matches(it, trimmedQuery) }
        .toList()
    val foldable = tree.folders.isNotEmpty() &&
        (filter == LibraryFilter.ALL || (filter == LibraryFilter.PLAYLISTS && playlistOwnerFilter == PlaylistOwnerFilter.ALL))
    val entryItems: List<LibraryUiItem> = when {
        !foldable -> matching
        trimmedQuery.isBlank() -> foldLibrary(matching, tree, null, freshFolders)
        else -> tree.folders.map { LibraryUiItem.Folder(it) }.filter { matches(it, trimmedQuery) } + matching
    }

    val artistItems: List<LibraryUiItem> =
        if (filter == LibraryFilter.ALL || filter == LibraryFilter.ARTISTS) {
            artists
                .map { LibraryUiItem.Artist(it) }
                .filter { matches(it, trimmedQuery) }
        } else {
            emptyList()
        }

    val dj = if (filter == LibraryFilter.ALL) {
        DjUi.libraryEntry()?.let { LibraryUiItem.Entry(it) }?.takeIf { matches(it, trimmedQuery) }
    } else {
        null
    }
    val pinnedDj = dj?.takeIf(::isPinnedItem)
    val podcastItems = if (filter == LibraryFilter.ALL) podcasts.filter { matches(it, trimmedQuery) } else emptyList()
    val rows = entryItems + podcastItems + artistItems + listOfNotNull(pinnedDj)
    val (pinned, rest) = rows.partition(::isPinnedItem)
    val sortedRest = sortedRows(rest, sortOrder, lastPlay)

    val positions = LibraryPins.pinned.withIndex().associate { (index, key) -> key to index }
    // The Library grid keys its rows by stableKey, and a repeated key stops the list. A saved
    // library or a list of artists can hold one item twice, so each key is kept once.
    return (
        pinned.sortedBy { positions[it.stableKey] ?: -1 } +
            listOfNotNull(dj?.takeUnless(::isPinnedItem)) + sortedRest
        ).distinctBy { it.stableKey }
}

/** When a row was last played, out of [played]: a folder with its latest playlist, and a [fresh] one before everything. */
internal fun lastPlays(played: Map<String, Long>, tree: FolderTree, fresh: Set<String> = emptySet()): (LibraryUiItem) -> Long = { item ->
    when (item) {
        is LibraryUiItem.Entry -> played[item.value.spotifyId]
        is LibraryUiItem.Artist -> played[item.value.id]
        is LibraryUiItem.Folder -> if (item.value.id in fresh) Long.MAX_VALUE else tree.playlistsIn(item.value.id).maxOfOrNull { played[it] ?: 0L }
        else -> null
    } ?: 0L
}

/** [rows] in [sortOrder]; the saved order of the listener is applied by [orderLibraryItems]. */
internal fun sortedRows(rows: List<LibraryUiItem>, sortOrder: LibrarySortOrder, lastPlay: (LibraryUiItem) -> Long): List<LibraryUiItem> = when (sortOrder) {
    LibrarySortOrder.RECENTS -> rows.map { it to lastPlay(it) }.sortedByDescending { it.second }.map { it.first }
    LibrarySortOrder.ADDED, LibrarySortOrder.UPDATED, LibrarySortOrder.CUSTOM -> rows
    LibrarySortOrder.ALPHABETICAL -> rows.sortedBy { it.title.lowercase(Locale.ROOT) }
    LibrarySortOrder.CREATOR -> rows.sortedWith(
        compareBy<LibraryUiItem> { creatorSortKey(it) }
            .thenBy { it.title.lowercase(Locale.ROOT) },
    )
}

/**
 * The rows of one level of the Library: [items] with each playlist that is in a folder replaced by
 * that folder, at the place of the first of its playlists. [parent] is the open folder, or null at
 * the top level; inside a folder only what it holds is returned. A pinned playlist keeps its own
 * row at the top level as well, because its pin is there. A folder with none of its playlists in
 * [items] comes last, or first when it was made in this session ([fresh]).
 */
internal fun foldLibrary(
    items: List<LibraryUiItem>,
    tree: FolderTree,
    parent: String?,
    fresh: Set<String> = emptySet(),
): List<LibraryUiItem> {
    if (tree.folders.isEmpty()) return if (parent == null) items else emptyList()
    val rows = LinkedHashMap<String, LibraryUiItem>()
    for (item in items) {
        val playlist = (item as? LibraryUiItem.Entry)?.value?.takeIf { it.isPlaylist }
        var above = playlist?.let { tree.folderOf(it.spotifyId) }
        if (parent == null && above != null && isPinnedItem(item)) rows[item.stableKey] = item
        var row: LibraryUiItem? = item
        while (above?.id != parent) {
            if (above == null) {
                row = null
                break
            }
            row = LibraryUiItem.Folder(above)
            above = tree.folder(above.parent)
        }
        if (row != null) rows.putIfAbsent(row.stableKey, row)
    }
    val unplaced = tree.foldersIn(parent).map { LibraryUiItem.Folder(it) }.filter { it.stableKey !in rows }
    val (new, empty) = unplaced.partition { it.value.id in fresh }
    return new + rows.values + empty
}

/**
 * The rows of the folder [id]: its playlists and folders in [sortOrder], then the playlists it
 * names that are no longer in the library. Those are listed only once the library was [loaded].
 */
internal fun buildFolderUiItems(
    entries: List<LibraryEntry>,
    tree: FolderTree,
    id: String,
    sortOrder: LibrarySortOrder,
    loaded: Boolean,
    freshFolders: Set<String> = emptySet(),
    played: Map<String, Long> = emptyMap(),
): List<LibraryUiItem> {
    val folder = tree.folder(id) ?: return emptyList()
    val rows = foldLibrary(entries.filter { it.isPlaylist }.map { LibraryUiItem.Entry(it) }, tree, id, freshFolders)
        .distinctBy { it.stableKey }
    val known = entries.mapTo(HashSet()) { it.spotifyId }
    val missing = if (loaded) folder.playlists.filter { it !in known }.map { LibraryUiItem.Missing(it) } else emptyList()
    return sortedRows(rows, sortOrder, lastPlays(played, tree, freshFolders)) + missing
}

/**
 * Applies saved positions to the current Library. New items follow in their default order. A folder
 * without a position of its own stands where the first of its playlists stood: an order saved before
 * the Library had folders names only the playlists.
 */
internal fun orderLibraryItems(items: List<LibraryUiItem>, keys: List<String>): List<LibraryUiItem> {
    if (keys.isEmpty()) return items
    val positions = keys.withIndex().associate { (index, key) -> key to index }
    return items.sortedBy { item ->
        positions[item.stableKey]
            ?: (item as? LibraryUiItem.Folder)?.value?.playlists?.mapNotNull { positions["entry:$it"] }?.minOrNull()
            ?: Int.MAX_VALUE
    }
}

/** Moves a visible item while preserving the positions of items hidden by the current filter. */
internal fun moveLibraryItem(
    order: List<String>,
    visible: List<String>,
    from: String,
    to: String,
): List<String> {
    val source = visible.indexOf(from)
    val target = visible.indexOf(to)
    if (source < 0 || target < 0 || source == target) return order
    val ordered = visible.toMutableList()
    ordered.add(target, ordered.removeAt(source))
    val visibleKeys = visible.toHashSet()
    val known = order.toHashSet()
    val replacements = ordered.iterator()
    return (order + visible.filterNot(known::contains)).map { key ->
        if (key in visibleKeys) replacements.next() else key
    }
}

/**
 * True when a playlist entry passes the owner restriction. The [SHORTCUTS] always pass, and smart
 * playlists are always the listener's own. The owner
 * is the text after the bullet separator in the subtitle.
 */
private fun matchesOwnerFilter(
    entry: LibraryEntry,
    ownerFilter: PlaylistOwnerFilter,
    accountName: String,
): Boolean {
    if (ownerFilter == PlaylistOwnerFilter.ALL) return true
    if (entry.spotifyId in SHORTCUTS) return true
    val owner = entry.subtitle.substringAfter(SUBTITLE_SEPARATOR, "").trim()
    return when (ownerFilter) {
        PlaylistOwnerFilter.ALL, PlaylistOwnerFilter.FOLDERS -> true
        PlaylistOwnerFilter.BY_YOU -> SmartPlaylists.isSmart(entry.spotifyId) || accountName.isNotBlank() &&
            (owner.equals(accountName, ignoreCase = true) ||
                owner.contains(accountName, ignoreCase = true))
        PlaylistOwnerFilter.BY_SPOTIFY -> owner.contains("Spotify", ignoreCase = true) ||
            entry.subtitle.contains("Made for", ignoreCase = true)
    }
}

/**
 * True when [item] is one of the [SHORTCUTS] and was not unpinned. Pinned rows stay at the top of
 * the Library list for every sort order.
 */
fun isPinnedShortcut(item: LibraryUiItem): Boolean =
    canTogglePin(item) && (item as LibraryUiItem.Entry).value.spotifyId !in LibraryPins.unpinned

/** True when [item] is shown in the pinned group: a pinned shortcut or a row the user pinned. */
fun isPinnedItem(item: LibraryUiItem): Boolean =
    isPinnedShortcut(item) || (!canTogglePin(item) && item.stableKey in LibraryPins.pinned)

/** True for the [SHORTCUTS], which are pinned until the user unpins them. */
fun canTogglePin(item: LibraryUiItem): Boolean {
    return item is LibraryUiItem.Entry && item.value.spotifyId in SHORTCUTS
}

/** The names of the playlists in [entries], without the [SHORTCUTS]. */
fun playlistNames(entries: List<LibraryEntry>): List<String> =
    entries.filter { it.isPlaylist && !canTogglePin(LibraryUiItem.Entry(it)) }.map { it.name }

/**
 * True when [item] matches the search [query]. A blank query matches every row.
 * Otherwise the title or subtitle must contain the query, as [FindText] compares. Playlist
 * and album rows also match on their artist names.
 */
private fun matches(item: LibraryUiItem, query: String): Boolean {
    val find = FindText(query)
    return when (item) {
        is LibraryUiItem.Show -> find.isIn(item.title, item.value.publisher)
        is LibraryUiItem.NewEpisodes -> find.isIn(item.title)
        is LibraryUiItem.Entry -> find.isIn(item.title, item.subtitle) || find.isIn(item.value.artists)
        else -> find.isIn(item.title, item.subtitle)
    }
}

/**
 * The sort key used by [LibrarySortOrder.CREATOR]: the artist name for artists, the publisher for podcasts,
 * the owner after the bullet separator for entries. Keys are lowercased with [Locale.ROOT].
 */
private fun creatorSortKey(item: LibraryUiItem): String = when (item) {
    is LibraryUiItem.Show -> item.value.publisher.lowercase(Locale.ROOT)
    is LibraryUiItem.Entry -> item.value.subtitle
        .substringAfter(SUBTITLE_SEPARATOR, item.value.subtitle)
        .trim()
        .lowercase(Locale.ROOT)
    else -> item.title.lowercase(Locale.ROOT)
}

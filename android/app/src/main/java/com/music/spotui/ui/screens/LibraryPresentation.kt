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
import com.music.spotui.dj.DjUi
import java.util.Locale

/** Spotify id of the Liked Songs shortcut entry. */
private const val LIKED_SONGS_ID = "liked-songs"

/** Id of the shortcut entry that lists downloaded songs. */
private const val DOWNLOADS_ID = "downloaded-offline"

/** Id of the shortcut entry that lists songs the playback cache plays offline. */
private const val CACHED_ID = "cached-offline"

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
 * Artists appear only for [LibraryFilter.ALL] and [LibraryFilter.ARTISTS].
 */
fun buildLibraryUiItems(
    entries: List<LibraryEntry>,
    artists: List<ArtistsModel>,
    filter: LibraryFilter,
    query: String,
    sortOrder: LibrarySortOrder,
    playlistOwnerFilter: PlaylistOwnerFilter = PlaylistOwnerFilter.ALL,
    accountName: String = "",
): List<LibraryUiItem> {
    val trimmedQuery = query.trim()

    val entryItems: List<LibraryUiItem.Entry> = entries
        .asSequence()
        .filter { entry ->
            when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.PLAYLISTS -> entry.isPlaylist &&
                    matchesOwnerFilter(entry, playlistOwnerFilter, accountName)
                LibraryFilter.ALBUMS -> !entry.isPlaylist
                LibraryFilter.ARTISTS -> false
                LibraryFilter.PODCASTS -> false
                LibraryFilter.ON_THIS_PHONE -> false
            }
        }
        .map { LibraryUiItem.Entry(it) }
        .filter { matches(it, trimmedQuery) }
        .toList()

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
    val rows = entryItems + artistItems + listOfNotNull(pinnedDj)
    val (pinned, rest) = rows.partition(::isPinnedItem)
    val sortedRest = when (sortOrder) {
        LibrarySortOrder.RECENTS, LibrarySortOrder.CUSTOM -> rest
        LibrarySortOrder.ALPHABETICAL -> rest.sortedBy { it.title.lowercase(Locale.ROOT) }
        LibrarySortOrder.CREATOR -> rest.sortedWith(
            compareBy<LibraryUiItem> { creatorSortKey(it) }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }

    val positions = LibraryPins.pinned.withIndex().associate { (index, key) -> key to index }
    // The Library grid keys its rows by stableKey, and a repeated key stops the list. A saved
    // library or a list of artists can hold one item twice, so each key is kept once.
    return (
        pinned.sortedBy { positions[it.stableKey] ?: -1 } +
            listOfNotNull(dj?.takeUnless(::isPinnedItem)) + sortedRest
        ).distinctBy { it.stableKey }
}

/** Applies saved positions to the current Library. New items follow in their default order. */
internal fun orderLibraryItems(items: List<LibraryUiItem>, keys: List<String>): List<LibraryUiItem> {
    if (keys.isEmpty()) return items
    val positions = keys.withIndex().associate { (index, key) -> key to index }
    return items.sortedBy { positions[it.stableKey] ?: Int.MAX_VALUE }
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
 * True when a playlist entry passes the owner restriction. The shortcut
 * entries (Liked Songs and Downloads) always pass. The owner is the text after
 * the bullet separator in the subtitle.
 */
private fun matchesOwnerFilter(
    entry: LibraryEntry,
    ownerFilter: PlaylistOwnerFilter,
    accountName: String,
): Boolean {
    if (ownerFilter == PlaylistOwnerFilter.ALL) return true
    if (entry.spotifyId == LIKED_SONGS_ID || entry.spotifyId == DOWNLOADS_ID || entry.spotifyId == CACHED_ID) return true
    val owner = entry.subtitle.substringAfter(SUBTITLE_SEPARATOR, "").trim()
    return when (ownerFilter) {
        PlaylistOwnerFilter.ALL -> true
        PlaylistOwnerFilter.BY_YOU -> accountName.isNotBlank() &&
            (owner.equals(accountName, ignoreCase = true) ||
                owner.contains(accountName, ignoreCase = true))
        PlaylistOwnerFilter.BY_SPOTIFY -> owner.contains("Spotify", ignoreCase = true) ||
            entry.subtitle.contains("Made for", ignoreCase = true)
    }
}

/**
 * True when [item] is one of the pinned shortcut entries, Liked Songs or
 * Downloads. Pinned rows stay at the top of the Library list for every sort order.
 */
fun isPinnedShortcut(item: LibraryUiItem): Boolean =
    canTogglePin(item) && (item as LibraryUiItem.Entry).value.spotifyId !in LibraryPins.unpinned

/** True when [item] is shown in the pinned group: a pinned shortcut or a row the user pinned. */
fun isPinnedItem(item: LibraryUiItem): Boolean =
    isPinnedShortcut(item) || (!canTogglePin(item) && item.stableKey in LibraryPins.pinned)

/** True for the shortcuts that can be pinned or unpinned: Liked Songs, Downloaded and Cached. */
fun canTogglePin(item: LibraryUiItem): Boolean {
    if (item !is LibraryUiItem.Entry) return false
    val id = item.value.spotifyId
    return id == LIKED_SONGS_ID || id == DOWNLOADS_ID || id == CACHED_ID
}

/**
 * True when [item] matches the search [query]. A blank query matches every row.
 * Otherwise the title or subtitle must contain the query, ignoring case. Playlist
 * and album rows also match on their artist names.
 */
private fun matches(item: LibraryUiItem, query: String): Boolean {
    if (query.isBlank()) return true
    if (item.title.contains(query, ignoreCase = true)) return true
    if (item.subtitle.contains(query, ignoreCase = true)) return true
    return item is LibraryUiItem.Entry &&
        item.value.artists.contains(query, ignoreCase = true)
}

/**
 * The sort key used by [LibrarySortOrder.CREATOR]: the artist name for artists,
 * the owner after the bullet separator for entries. Keys are lowercased with [Locale.ROOT].
 */
private fun creatorSortKey(item: LibraryUiItem): String = when (item) {
    is LibraryUiItem.Artist -> item.value.name.lowercase(Locale.ROOT)
    is LibraryUiItem.Entry -> item.value.subtitle
        .substringAfter(SUBTITLE_SEPARATOR, item.value.subtitle)
        .trim()
        .lowercase(Locale.ROOT)
}

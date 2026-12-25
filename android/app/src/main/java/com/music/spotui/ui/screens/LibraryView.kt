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

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.data.preferences.getPodcastSortOrder
import com.music.spotui.data.preferences.isLibraryPlaylistFilterActive
import com.music.spotui.data.preferences.setLibraryCustomOrder
import com.music.spotui.data.preferences.setLibraryPlaylistFilterActive
import com.music.spotui.data.preferences.setLibrarySortOrder
import com.music.spotui.data.preferences.setPodcastSortOrder
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowDates
import com.music.spotui.podcast.ShowInfo

/**
 * What the listener chose on the Library page: filters, search, order, and an order that is being
 * changed. Choices that last are written to the settings as they are made.
 */
@Stable
internal class LibraryView(
    private val context: Context,
    searchActive: MutableState<Boolean>,
    query: MutableState<String>,
    sortSheetOpen: MutableState<Boolean>,
    filterName: MutableState<String>,
    ownerName: MutableState<String>,
    sortName: MutableState<String>,
    podcastSortName: MutableState<String>,
) {
    var searchActive by searchActive
    var query by query
    var sortSheetOpen by sortSheetOpen
    private var filterName by filterName
    private var ownerName by ownerName
    private var sortName by sortName
    private var podcastSortName by podcastSortName

    val filter: LibraryFilter get() = LibraryFilter.valueOf(filterName)
    val owner: PlaylistOwnerFilter get() = PlaylistOwnerFilter.valueOf(ownerName)
    val sortOrder: LibrarySortOrder get() = orderNamed(sortName)
    val podcastOrder: LibrarySortOrder get() = orderNamed(podcastSortName)

    /** The keys of the entries in the listener's own order, empty while there is none. */
    var customOrder by mutableStateOf(getLibraryCustomOrder(context))
        private set
    private var initialOrder by mutableStateOf<List<String>>(emptyList())

    /** The order while it is being changed, or null. */
    private var draftOrder by mutableStateOf<List<String>?>(null)

    val editing: Boolean get() = draftOrder != null

    /** The keys the entries are put in the order of; empty for the order they come in. */
    val order: List<String>
        get() = draftOrder ?: if (sortOrder == LibrarySortOrder.CUSTOM) customOrder else emptyList()

    fun toggleFilter(chosen: LibraryFilter) = showFilter(if (chosen == filter) LibraryFilter.ALL else chosen)

    fun toggleOwner(chosen: PlaylistOwnerFilter) {
        ownerName = (if (chosen == owner) PlaylistOwnerFilter.ALL else chosen).name
    }

    fun clearFilter() = showFilter(LibraryFilter.ALL)

    private fun showFilter(chosen: LibraryFilter) {
        filterName = chosen.name
        setLibraryPlaylistFilterActive(context, chosen == LibraryFilter.PLAYLISTS)
        ownerName = PlaylistOwnerFilter.ALL.name
    }

    fun closeSearch() {
        searchActive = false
        query = ""
    }

    /** Ends the search and shows every entry. */
    fun showEverything() {
        closeSearch()
        clearFilter()
    }

    fun sortBy(chosen: LibrarySortOrder) {
        sortName = chosen.name
        setLibrarySortOrder(context, chosen.name)
    }

    fun sortPodcastsBy(chosen: LibrarySortOrder) {
        podcastSortName = chosen.name
        setPodcastSortOrder(context, chosen.name)
    }

    fun startEditing(keys: List<String>) {
        initialOrder = keys
        draftOrder = keys
    }

    /** Ends the change of the order without saving it. */
    fun stopEditing() {
        draftOrder = null
    }

    /** Moves the entry [from] to the place of [to] among the entries on screen, whose keys are [shown]. */
    fun move(shown: List<String>, from: String, to: String) {
        draftOrder?.let { draftOrder = moveLibraryItem(it, shown, from, to) }
    }

    fun saveOrder() {
        val edited = draftOrder
        if (edited != null && edited != initialOrder) {
            customOrder = edited
            sortName = LibrarySortOrder.CUSTOM.name
            setLibraryCustomOrder(context, edited)
        }
        draftOrder = null
    }

    fun restoreDefaultOrder() {
        customOrder = emptyList()
        sortName = LibrarySortOrder.RECENTS.name
        setLibraryCustomOrder(context, emptyList())
        draftOrder = null
    }

    private fun orderNamed(name: String): LibrarySortOrder =
        LibrarySortOrder.entries.firstOrNull { it.name == name } ?: LibrarySortOrder.RECENTS
}

/** The choices of the Library page; those that are not settings survive the page being left as well. */
@Composable
internal fun rememberLibraryView(context: Context): LibraryView {
    val sortSheetOpen = rememberSaveable { mutableStateOf(false) }
    val searchActive = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val filterName = rememberSaveable {
        mutableStateOf((if (isLibraryPlaylistFilterActive(context)) LibraryFilter.PLAYLISTS else LibraryFilter.ALL).name)
    }
    val ownerName = rememberSaveable { mutableStateOf(PlaylistOwnerFilter.ALL.name) }
    val sortName = rememberSaveable { mutableStateOf(getLibrarySortOrder(context)) }
    val podcastSortName = rememberSaveable { mutableStateOf(getPodcastSortOrder(context)) }
    return remember { LibraryView(context, searchActive, query, sortSheetOpen, filterName, ownerName, sortName, podcastSortName) }
}

/**
 * The followed podcast shows in [order], or null before they were read. They are read from the
 * account at most every few minutes; their newest episodes only for the order that needs them.
 */
@Composable
internal fun rememberFollowedShows(order: LibrarySortOrder): List<ShowInfo>? {
    val context = LocalContext.current
    val followed by Podcasts.followed.collectAsState()
    val latestEpisodes by ShowDates.latest.collectAsState()
    val shows = remember(followed, order, latestEpisodes) {
        followed?.let { sortedShows(it, order, latestEpisodes) }
    }
    LaunchedEffect(order == LibrarySortOrder.UPDATED) {
        Podcasts.refreshFollowed(context)
        if (order == LibrarySortOrder.UPDATED) ShowDates.refresh(context)
    }
    return shows
}

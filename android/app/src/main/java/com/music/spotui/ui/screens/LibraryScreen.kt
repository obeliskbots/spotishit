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

@file:JvmName("LibraryScreeenKt")

package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.dj.DjUi
import com.music.spotui.library.LibraryFolders
import com.music.spotui.modes.AppModes
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.create.CreateFlow
import com.music.spotui.ui.drive.rememberDriveEntry
import com.music.spotui.ui.drive.withDrive
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.folderRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.window.insidePage
import com.music.spotui.update.RefreshCatalogOnConnectionChange
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.customizePart

/**
 * The "Your Library" screen: header, filter chips, sort bar and the saved
 * playlists, albums, artists and shortcuts of the signed-in account.
 *
 * [onOpenProfilePanel] is supplied by the host so the account button can open
 * the shared profile panel.
 */
@Composable
fun LibraryScreen(
    navController: NavController,
    onOpenProfilePanel: (AccountModel) -> Unit,
) {
    val context = LocalContext.current
    val modes by AppModes.state.collectAsState()
    LaunchedEffect(context) { AppModes.ensure(context) }
    if (modes.spotify) {
        AccountLibrary(navController, showLocal = modes.local, onOpenProfilePanel)
    } else {
        LocalLibraryScreen(navController)
    }
}

/** The library of the signed-in account, with the music on this phone behind a filter when [showLocal]. */
@Composable
private fun AccountLibrary(
    navController: NavController,
    showLocal: Boolean,
    onOpenProfilePanel: (AccountModel) -> Unit,
) {
    val context = LocalContext.current
    val viewModel: LibraryViewModel = hiltViewModel()
    val entriesResponse by viewModel.entries.collectAsState()
    val accountResponse by viewModel.account.collectAsState()
    val artists by viewModel.followedArtists.collectAsState()
    LaunchedEffect(viewModel) { viewModel.refreshIfStale() }
    RefreshCatalogOnConnectionChange(viewModel::refresh)

    val view = rememberLibraryView(context)
    val editing = view.editing
    // An unsaved order exists only in this composition.
    HiddenUiRelease.KeepWhile(editing, "library order")
    BackHandler(enabled = editing) { view.stopEditing() }
    val grid = PageStyles.grid
    val filter = view.filter
    val owner = view.owner
    val sortOrder = view.sortOrder
    val query = view.query
    val shows = rememberFollowedShows(view.podcastOrder)

    val saved = (entriesResponse as? Response.Success<List<LibraryEntry>>)?.data.orEmpty()
    val drive = rememberDriveEntry()
    val entries = remember(saved, drive) { withDrive(saved, drive) }
    val account = (accountResponse as? Response.Success<AccountModel>)?.data ?: AccountModel()
    LibraryPins.ensure(context)
    val unpinnedKey = LibraryPins.unpinned
    val pinnedKey = LibraryPins.pinned
    LaunchedEffect(entries) { LibraryFolders.open(context) }
    val tree = LibraryFolders.tree
    val freshFolders = LibraryFolders.fresh
    val leaving = LibraryFolders.leaving
    val defaultItems = remember(entries, artists, filter, query, sortOrder, owner, account.name, unpinnedKey, pinnedKey, tree, freshFolders, leaving) {
        buildLibraryUiItems(entries, artists, filter, query, sortOrder, owner, account.name, tree, freshFolders, leaving)
    }
    val order = view.order
    val items = remember(defaultItems, order) { orderLibraryItems(defaultItems, order) }

    val menus = remember { LibraryMenus() }
    val keyboard = LocalSoftwareKeyboardController.current
    val startReorder: () -> Unit = {
        menus.item = null
        keyboard?.hide()
        val allItems = if (filter == LibraryFilter.ALL && query.isBlank()) {
            defaultItems
        } else {
            buildLibraryUiItems(
                entries, artists, LibraryFilter.ALL, "", sortOrder,
                tree = tree, freshFolders = freshFolders, hidden = leaving,
            )
        }
        view.startEditing((order + allItems.map { it.stableKey }).distinct())
    }
    LibraryRowMenus(menus, account.name, viewModel, navController, startReorder)
    RefreshAfterCreating(viewModel)
    if (view.sortSheetOpen) LibraryOrderSheet(view)

    Box(
        Modifier.fillMaxSize().themedBackground(AppBackground),
    ) {
        LibraryAmbientBackdrop(remember(items) { items.firstNotNullOfOrNull { it.libraryCover() } })
        Column(Modifier.fillMaxSize().customizePart(Part.LIBRARY_BACKDROP).statusBarsPadding()) {
            LibraryTop(
                view = view,
                account = account,
                showFolders = tree.folders.isNotEmpty(),
                showLocal = showLocal,
                showPodcasts = !shows.isNullOrEmpty() || filter == LibraryFilter.PODCASTS,
                onOpenAccount = { onOpenProfilePanel(account) },
                onCreatePlaylist = { CreateFlow.openMenu(playlistNames(entries)) },
                onServers = { navController.navigate(Routes.Servers.route) },
            )
            LibraryOrderRow(view, shows, items.size)
            Box(Modifier.weight(1f).customizePart(Part.LIBRARY_LAYOUT), contentAlignment = Alignment.TopStart) {
                if (filter == LibraryFilter.PODCASTS) {
                    LibraryPodcastSection(shows, query, grid) { show -> navController.navigate(showRoute(show.id, show.name)) }
                } else if (filter == LibraryFilter.ON_THIS_PHONE && showLocal) {
                    LocalLibrarySection(navController, query = query, showSubChips = true)
                } else when (entriesResponse) {
                    is Response.Loading<*> -> LibrarySkeleton(grid)
                    is Response.Success<*> -> if (items.isEmpty()) {
                        LibraryEmptyState(
                            filtered = filter != LibraryFilter.ALL || query.isNotBlank(),
                            query = query,
                            onClearFilters = view::showEverything,
                            onRefresh = { viewModel.refresh() },
                        )
                    } else {
                        LibraryItems(items, view, menus, navController, startReorder)
                    }

                    else -> LibraryErrorState { viewModel.refresh() }
                }
            }
        }
    }
}

/** Reloads the list after the create flow adds a playlist. */
@Composable
private fun RefreshAfterCreating(viewModel: LibraryViewModel) {
    val createRevision = CreateFlow.revision
    LaunchedEffect(createRevision) {
        if (createRevision > 0) viewModel.refresh()
    }
}

/** The sheet with the orders of what is shown: the podcasts or everything else. */
@Composable
private fun LibraryOrderSheet(view: LibraryView) {
    val podcasts = view.filter == LibraryFilter.PODCASTS
    LibrarySortSheet(
        sortOrder = if (podcasts) view.podcastOrder else view.sortOrder,
        hasCustomOrder = !podcasts && view.customOrder.isNotEmpty(),
        podcasts = podcasts,
        onSortSelected = {
            if (podcasts) view.sortPodcastsBy(it) else view.sortBy(it)
            view.sortSheetOpen = false
        },
        onDismiss = { view.sortSheetOpen = false },
    )
}

/** The title bar, or the open search, and the filters below it. */
@Composable
private fun LibraryTop(
    view: LibraryView,
    account: AccountModel,
    showFolders: Boolean,
    showLocal: Boolean,
    showPodcasts: Boolean,
    onOpenAccount: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onServers: () -> Unit,
) {
    Column(Modifier.customizePart(Part.LIBRARY_TOP)) {
        LibraryHeader(
            account = account,
            searchActive = view.searchActive,
            query = view.query,
            onQueryChange = { view.query = it },
            onOpenSearch = { view.searchActive = true },
            onCloseSearch = view::closeSearch,
            onOpenAccount = onOpenAccount,
            onCreatePlaylist = onCreatePlaylist,
        )
        AnimatedVisibility(
            visible = !view.searchActive,
            enter = fadeIn(tween(220)) + expandVertically(tween(300)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(220)),
        ) {
            LibraryFilterRow(
                modifier = if (PageStyles.grid && view.filter != LibraryFilter.ON_THIS_PHONE) Modifier else Modifier.insidePage(),
                filter = view.filter,
                ownerFilter = view.owner,
                showFolderChip = showFolders,
                showLocalChip = showLocal,
                showPodcastChip = showPodcasts,
                onFilterSelected = view::toggleFilter,
                onOwnerSelected = view::toggleOwner,
                onClearFilter = view::clearFilter,
                onServers = onServers,
            )
        }
    }
}

/** The line above the list: its order and layout, or the buttons of an order that is being changed. */
@Composable
private fun LibraryOrderRow(view: LibraryView, shows: List<ShowInfo>?, itemCount: Int) {
    val filter = view.filter
    if (view.editing) {
        LibraryOrderBar(onRestoreDefault = view::restoreDefaultOrder, onDone = view::saveOrder)
        return
    }
    val podcasts = filter == LibraryFilter.PODCASTS
    if (filter == LibraryFilter.ON_THIS_PHONE || podcasts && shows.isNullOrEmpty()) return
    val context = LocalContext.current
    val grid = PageStyles.grid
    val query = view.query
    LibrarySortBar(
        sortOrder = if (podcasts) view.podcastOrder else view.sortOrder,
        count = if (podcasts) remember(shows, query) { shows.orEmpty().count { it.matches(query) } } else itemCount,
        searching = view.searchActive,
        grid = grid,
        onClick = { view.sortSheetOpen = true },
        onToggleGrid = { PageStyles.setGrid(context, !grid) },
    )
}

/** The entries of the library, with the pinned ones in a group or on a shelf of their own. */
@Composable
private fun LibraryItems(
    items: List<LibraryUiItem>,
    view: LibraryView,
    menus: LibraryMenus,
    navController: NavController,
    onReorder: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val grid = PageStyles.grid
    val editing = view.editing
    val pinnedCount = items.count { isPinnedItem(it) }
    val onShelf = PageStyles.current.shelf && !editing && !LibraryPins.folded
    val shelf = remember(items, onShelf) { if (onShelf) items.filter(::isPinnedItem) else emptyList() }
    val visibleItems = if (LibraryPins.folded || onShelf) items.filterNot(::isPinnedItem) else items
    val pinnedHeader: (@Composable () -> Unit)? = if (pinnedCount > 0) {
        {
            PinnedGroupHeader(
                count = pinnedCount,
                folded = LibraryPins.folded,
                onToggle = { LibraryPins.toggleFolded(context) },
            )
        }
    } else {
        null
    }
    key(grid) {
        LibraryCollection(
            items = visibleItems,
            grid = grid,
            pinnedHeader = pinnedHeader,
            shelf = shelf,
            onOpen = { openLibraryItem(it, navController) },
            onLongPress = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                when (it) {
                    is LibraryUiItem.Folder -> FolderFlow.options(it.value.id, onReorder = onReorder)
                    is LibraryUiItem.Missing -> Unit
                    else -> menus.item = it
                }
            },
            onMove = if (editing) ({ from, to -> view.move(visibleItems.map { it.stableKey }, from, to) }) else null,
        )
    }
}

internal fun openLibraryItem(item: LibraryUiItem, navController: NavController) {
    when (item) {
        is LibraryUiItem.Artist -> navController.navigate(artistRoute(item.value.name, item.value.id))
        is LibraryUiItem.Entry -> openLibraryEntry(item.value, navController)
        is LibraryUiItem.Folder -> navController.navigate(folderRoute(item.value.id))
        is LibraryUiItem.Missing -> com.music.spotui.update.AppNotice.show(Lang.t("No longer available"), com.music.spotui.update.AppNoticeKind.INFO)
    }
}

private fun openLibraryEntry(entry: LibraryEntry, navController: NavController) {
    if (DjUi.libraryOpen(entry, navController)) return
    when {
        entry.spotifyId == HomeCache.LIKED_SONGS_ID -> navController.navigate(Routes.Liked.route)
        entry.spotifyId == HomeCache.DOWNLOADS_ID -> navController.navigate(Routes.Downloads.route)
        entry.spotifyId == HomeCache.CACHED_ID -> navController.navigate(Routes.Cached.route)
        entry.spotifyId == HomeCache.DRIVE_ID -> navController.navigate(Routes.DriveSongs.route)
        entry.isPlaylist -> navController.navigate(playlistRoute(entry.spotifyId, entry.name))
        else -> navController.navigate(albumRoute(entry.name, entry.artists, id = entry.spotifyId))
    }
}

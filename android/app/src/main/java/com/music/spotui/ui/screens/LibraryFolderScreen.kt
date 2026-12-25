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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.data.preferences.setLibrarySortOrder
import com.music.spotui.data.api.Response
import com.music.spotui.di.PhoneList
import com.music.spotui.library.LibraryFolders
import com.music.spotui.stream.Lang
import com.music.spotui.ui.create.CreateFlow
import com.music.spotui.ui.navigation.folderRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.music.spotui.vibes.PageStyles

/** How many playlists of a folder are read at the same time before it plays. */
private const val READS_AT_ONCE = 4

/**
 * The page of the Library folder [folderId], laid out as the Library is: the name with the folder's
 * menu, a control that adds a playlist or folder to it and one that plays everything in it, the
 * sort bar, and its playlists and folders. The page closes when the folder is deleted.
 */
@Composable
fun LibraryFolderScreen(navController: NavController, folderId: String) {
    val context = LocalContext.current
    val viewModel: LibraryViewModel = hiltViewModel()
    val player: PlayerViewModel = hiltViewModel()
    val entriesResponse by viewModel.entries.collectAsState()
    val accountResponse by viewModel.account.collectAsState()
    val entries = (entriesResponse as? Response.Success<List<LibraryEntry>>)?.data.orEmpty()
    val account = (accountResponse as? Response.Success<AccountModel>)?.data ?: AccountModel()
    LaunchedEffect(viewModel) { viewModel.refreshIfStale() }
    LaunchedEffect(entries) { LibraryFolders.open(context) }
    val created = CreateFlow.revision
    LaunchedEffect(created) { if (created > 0) viewModel.refresh() }
    LibraryPins.ensure(context)

    val tree = LibraryFolders.tree
    val folder = tree.folder(folderId)
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(folder == null) {
        if (folder != null) seen = true else if (seen) navController.popBackStack()
    }
    // The name stays while the page closes after the folder was deleted.
    var name by rememberSaveable { mutableStateOf("") }
    if (folder != null && folder.name != name) name = folder.name

    var sortName by rememberSaveable { mutableStateOf(getLibrarySortOrder(context)) }
    val sortOrder = LibrarySortOrder.entries.firstOrNull { it.name == sortName && it != LibrarySortOrder.CUSTOM } ?: LibrarySortOrder.RECENTS
    val grid = PageStyles.grid
    var sortOpen by rememberSaveable { mutableStateOf(false) }
    val loaded = entries.any { it.isPlaylist && !canTogglePin(LibraryUiItem.Entry(it)) }
    val fresh = LibraryFolders.fresh
    val items = remember(entries, tree, folderId, sortOrder, loaded, fresh) {
        buildFolderUiItems(entries, tree, folderId, sortOrder, loaded, fresh)
    }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var menuItem by remember { mutableStateOf<LibraryUiItem?>(null) }
    var choosingFor by remember { mutableStateOf<Pair<List<SongsModel>, String>?>(null) }
    var gathering by remember { mutableStateOf(false) }

    fun playAll() {
        if (gathering) return
        val ids = playlistsInOrder(items, tree.playlistsIn(folderId), entries)
        gathering = true
        scope.launch {
            val songs = songsOf(ids, viewModel)
            gathering = false
            if (songs.isEmpty()) {
                AppNotice.show(Lang.t("This folder is empty"), AppNoticeKind.INFO)
            } else {
                playOrToggleCollection(player, songs, PhoneList(name, folderRoute(folderId)), context)
            }
        }
    }

    choosingFor?.let { (songs, fromId) ->
        AddToPlaylistSheet(
            songs = songs,
            fromId = fromId,
            fromRows = songs,
            onDismiss = { choosingFor = null },
            excludeId = fromId,
        )
    }
    menuItem?.let { item ->
        LibraryItemSheet(
            item = item,
            accountName = account.name,
            viewModel = viewModel,
            navController = navController,
            scope = scope,
            onMessage = { AppNotice.show(Lang.t(it), AppNoticeKind.INFO) },
            onReorder = null,
            onAddToPlaylist = { songs, fromId -> choosingFor = songs to fromId },
            onDismiss = { menuItem = null },
        )
    }
    if (sortOpen) {
        LibrarySortSheet(
            sortOrder = sortOrder,
            hasCustomOrder = false,
            onSortSelected = {
                sortName = it.name
                setLibrarySortOrder(context, it.name)
                sortOpen = false
            },
            onDismiss = { sortOpen = false },
        )
    }

    Box(Modifier.fillMaxSize().themedBackground(AppBackground)) {
        LibraryAmbientBackdrop(remember(items) { items.firstNotNullOfOrNull { it.libraryCover() } })
        val colour = libraryHeaderColour()
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryIconButton(label = Lang.t("Back"), onClick = { navController.popBackStack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(24.dp), tint = colour)
                }
                Text(
                    Lang.name(name),
                    Modifier.weight(1f).padding(horizontal = 6.dp),
                    color = colour,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LibraryIconButton(label = Lang.t("More options"), onClick = { FolderFlow.options(folderId, onPage = true) }) {
                    Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(24.dp), tint = colour.copy(alpha = 0.7f))
                }
                LibraryIconButton(
                    label = Lang.t("Add to this folder"),
                    onClick = { CreateFlow.openMenu(playlistNames(entries), folderId) },
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(26.dp), tint = colour)
                }
                LibraryIconButton(label = Lang.t("Play"), onClick = ::playAll) {
                    if (gathering) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = colour, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(30.dp), tint = colour)
                    }
                }
            }
            LibrarySortBar(
                sortOrder = sortOrder,
                count = items.size,
                searching = false,
                grid = grid,
                onClick = { sortOpen = true },
                onToggleGrid = { PageStyles.setGrid(context, !grid) },
            )
            Box(Modifier.weight(1f)) {
                if (items.isEmpty() && folder != null) {
                    EmptyFolder()
                } else {
                    androidx.compose.runtime.key(grid) {
                        LibraryCollection(
                            items = items,
                            grid = grid,
                            pinnedHeader = null,
                            onOpen = { openLibraryItem(it, navController) },
                            onLongPress = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                when (it) {
                                    is LibraryUiItem.Folder -> FolderFlow.options(it.value.id)
                                    is LibraryUiItem.Missing -> FolderFlow.movePlaylist(it.id, it.title)
                                    else -> menuItem = it
                                }
                            },
                            onMove = null,
                        )
                    }
                }
            }
        }
    }
}

/** What the page of an empty folder shows. */
@Composable
private fun EmptyFolder() {
    Column(
        Modifier.fillMaxWidth().padding(top = 88.dp, start = 40.dp, end = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(MenuGlyphs.Folder, contentDescription = null, modifier = Modifier.size(48.dp), tint = ZiroTextSecondary)
        Text(
            Lang.t("This folder looks empty"),
            Modifier.padding(top = 16.dp),
            color = ZiroTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Text(
            Lang.t("Add playlists from Your Library."),
            Modifier.padding(top = 6.dp),
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
    }
}

/** The playlists of a folder and of the folders in it that can be read, those shown first leading. */
private fun playlistsInOrder(items: List<LibraryUiItem>, inside: Set<String>, entries: List<LibraryEntry>): List<String> {
    val shown = items.mapNotNull { (it as? LibraryUiItem.Entry)?.value?.spotifyId }
    return (shown + entries.map { it.spotifyId }.filter { it in inside }).distinct()
}

/** The songs of the playlists [ids], in that order and each song once. */
private suspend fun songsOf(ids: List<String>, viewModel: LibraryViewModel): List<SongsModel> = coroutineScope {
    val gate = Semaphore(READS_AT_ONCE)
    ids.map { id ->
        async {
            gate.withPermit {
                runCatching { viewModel.heldJoinedPlaylistSongs(id).ifEmpty { viewModel.playlistSongs(id) } }.getOrNull().orEmpty()
            }
        }
    }.flatMap { it.await() }.distinctBy { it.id }
}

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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** What is open over the Library page for one of its rows. */
@Stable
internal class LibraryMenus {
    /** The entry whose menu is open: share, edit, pin, delete or remove. */
    var item by mutableStateOf<LibraryUiItem?>(null)

    /** The songs of a playlist that are being added to another one, with the id they come from. */
    var choosingFor by mutableStateOf<Pair<List<SongsModel>, String>?>(null)

    /** A short confirmation that waits to be shown. */
    var feedback by mutableStateOf<String?>(null)
}

/** The long-press menu of a row, the playlists it can be added to, and what is said afterwards. */
@Composable
internal fun LibraryRowMenus(
    menus: LibraryMenus,
    accountName: String,
    viewModel: LibraryViewModel,
    navController: NavController,
    onReorder: () -> Unit,
) {
    val actionScope = rememberCoroutineScope()
    menus.choosingFor?.let { (songs, fromId) ->
        AddToPlaylistSheet(
            songs = songs,
            fromId = fromId,
            fromRows = songs,
            onDismiss = { menus.choosingFor = null },
            excludeId = fromId,
        )
    }
    menus.item?.let { item ->
        LibraryItemSheet(
            item = item,
            accountName = accountName,
            viewModel = viewModel,
            navController = navController,
            scope = actionScope,
            onMessage = { menus.feedback = it },
            onReorder = onReorder,
            onAddToPlaylist = { songs, fromId -> menus.choosingFor = songs to fromId },
            onDismiss = { menus.item = null },
        )
    }
    val feedback = menus.feedback
    LaunchedEffect(feedback) {
        feedback?.let {
            AppNotice.show(Lang.t(it), noticeKind(it))
            menus.feedback = null
        }
    }
}

/** The look of the notice for [message], one of the messages of the row menu. */
private fun noticeKind(message: String): AppNoticeKind {
    val lower = message.lowercase()
    return when {
        lower.startsWith("couldn't") -> AppNoticeKind.ERROR
        lower.startsWith("removed") || lower.startsWith("unfollowed") -> AppNoticeKind.DELETED
        lower.startsWith("saved") -> AppNoticeKind.SUCCESS
        else -> AppNoticeKind.INFO
    }
}

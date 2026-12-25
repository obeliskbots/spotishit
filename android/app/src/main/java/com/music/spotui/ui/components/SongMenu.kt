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

package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.SearchOverlay

/**
 * Opens [SongOptionsSheet] from code outside Compose, such as the opened search. The sheet is drawn
 * by [SongMenuHost] in the App shell.
 */
object SongMenu {
    internal class Request(val id: Long, val song: SongsModel, val artistId: String)

    private var nextId = 0L

    /** The open menu, or null. */
    internal var request by mutableStateOf<Request?>(null)
        private set

    /** Opens the menu of [song]; [artistId] is the catalog id of its first artist, or empty when unknown. */
    @JvmStatic
    fun open(song: SongsModel, artistId: String) {
        SearchOverlay.sheetOpening()
        request = Request(nextId++, song, artistId)
    }

    internal fun close() {
        request = null
    }
}

/** Draws the menu opened through [SongMenu]. Placed once in the App shell; the menu closes when [route] changes. */
@Composable
fun SongMenuHost(navController: NavController, route: String?) {
    DisposableEffect(route) { onDispose { SongMenu.close() } }
    val open = SongMenu.request ?: return
    key(open.id) {
        SongOptionsSheet(open.song, navController, LocalContext.current, onDismiss = SongMenu::close, artistId = open.artistId)
    }
}

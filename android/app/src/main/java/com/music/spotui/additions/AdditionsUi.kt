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

package com.music.spotui.additions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The songs the listener added on this phone to [playlistId], as they are now. */
@Composable
internal fun rememberAdditions(playlistId: String): List<Addition> {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Additions.load(context) } }
    val all by Additions.all.collectAsState()
    return all[playlistId].orEmpty()
}

/**
 * The rows of a playlist page: [rows] as Spotify lists them, joined with [additions]
 * ([AdditionRows.join], which explains [whole]). A song that Spotify lists without a name is shown
 * under the name this phone or the catalog still knows, as a song that cannot be played.
 */
@Composable
internal fun rememberPlaylistRows(rows: List<SongsModel>, additions: List<Addition>, whole: Boolean): List<SongsModel> {
    val context = LocalContext.current
    val nameless = remember(rows) { RemovedSongs.nameless(rows) }
    var names by remember { mutableStateOf(emptyMap<String, SongsModel>()) }
    LaunchedEffect(nameless) {
        if (!names.keys.containsAll(nameless)) names = names + RemovedSongs.names(context, nameless)
    }
    return remember(rows, names, additions, whole) {
        AdditionRows.join(RemovedSongs.named(rows, names), additions, whole)
    }
}

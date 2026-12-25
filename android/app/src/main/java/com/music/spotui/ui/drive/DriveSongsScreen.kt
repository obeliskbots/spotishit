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
package com.music.spotui.ui.drive

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStore
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.StorageBar
import com.music.spotui.ui.components.StorageColors
import com.music.spotui.ui.components.StoragePart
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.CollectionLook
import com.music.spotui.ui.screens.LocalEntry
import com.music.spotui.ui.screens.LocalSongsKind
import com.music.spotui.ui.screens.LocalSongsPage
import com.music.spotui.ui.screens.LocalSortField
import com.music.spotui.ui.screens.copyLine
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SongsInDrive = LocalSongsKind(
    id = "drive",
    title = NAME,
    route = Routes.DriveSongs.route,
    look = CollectionLook(top = Color(0xFF1D3F7A), barTop = Color(0xFF1C3A70), barBottom = Color(0xFF182541)),
    sortFields = LocalSortField.entries,
    noMatch = "No songs match ‘{}’",
    emptyTitle = "No songs yet",
    emptyText = "",
)

/** The songs in Google Drive as a list to play, sort, search and clear up. */
@Composable
internal fun DriveSongsScreen(navController: NavController) {
    val context = LocalContext.current
    val state by DriveStore.state(context).collectAsState()
    val room = maxOf(state.room, state.songBytes)
    val nameColor = ZiroTextPrimary
    // The list is read again when a song is added or removed.
    val copies by produceState<List<DriveCopy>?>(null, state.songs, state.songBytes) {
        value = withContext(Dispatchers.IO) { DriveCopies.all(context) }
    }
    val entries = remember(copies, nameColor) { copies.orEmpty().map { entryOf(it, nameColor) } }
    LocalSongsPage(
        navController = navController,
        kind = SongsInDrive,
        entries = entries,
        loaded = copies != null,
        countText = songCount(entries.size) + " · " + Lang.format("{} of {}", driveSize(state.songBytes), driveSize(room)),
        details = { SpaceOfSongs(copies.orEmpty(), room) },
        coming = DriveDownloads.sending.value,
        board = DriveDownloads.board,
        onRemove = { chosen ->
            val files = chosen.mapTo(HashSet(), LocalEntry::key)
            AppAlert.confirm(context, "Remove songs from Google Drive?", "", "Remove") {
                discard(context, copies.orEmpty().filter { it.file in files })
            }
        },
    )
}

/** What the songs take of the [room] that they may have in Google Drive. */
@Composable
private fun SpaceOfSongs(copies: List<DriveCopy>, room: Long) {
    fun part(label: String, songs: List<DriveCopy>, color: Color) =
        songs.sumOf(DriveCopy::bytes).let { StoragePart(label, it, driveSize(it), color) }
    val (lossless, lossy) = copies.partition(DriveCopy::lossless)
    StorageBar(
        listOf(part("Lossless", lossless, DownloadColors.Accent), part("Lossy", lossy, StorageColors.Second)),
        total = room,
        free = driveSize(room - copies.sumOf(DriveCopy::bytes)),
    )
}

private fun entryOf(copy: DriveCopy, nameColor: Color): LocalEntry {
    return LocalEntry(
        song = copy.song,
        key = copy.file,
        extension = copy.source,
        quality = copy.kbps.toInt(),
        sizeBytes = copy.bytes,
        addedAt = copy.sentAt,
        detail = copyLine(copy.source, copy.lossless, listOf(copy.audio.format, driveSize(copy.bytes)), nameColor),
    )
}

private fun discard(context: Context, copies: List<DriveCopy>) {
    val app = context.applicationContext
    Drive.worker.execute {
        val removed = Drive.attempt(app, "removing songs") { api -> DriveSongs.discard(app, api, copies) }
        if (!removed) AppNotice.error(Lang.t("Couldn't remove the songs"))
    }
}

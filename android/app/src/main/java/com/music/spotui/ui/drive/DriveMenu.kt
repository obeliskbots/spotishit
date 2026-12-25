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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.stream.Lang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The Google Drive row in the menu of a song: its words, whether Drive holds the song, and its action. */
internal class DriveRow(val label: String, val held: Boolean, val enabled: Boolean, val onClick: () -> Unit)

/** The [DriveRow] of [song], or null when it cannot go to Drive. */
@Composable
internal fun rememberDriveRow(song: SongsModel?): DriveRow? {
    val context = LocalContext.current
    if (song == null || !DriveDownloads.takes(context, song)) return null
    val held by produceState(false, song.url, DriveDownloads.revision.value) {
        value = withContext(Dispatchers.IO) { DriveDownloads.holds(context, song) }
    }
    val row = DriveDownloads.board.row(song.url).value
    val sending = row?.phase == DownloadBoard.Phase.QUEUED || row?.phase == DownloadBoard.Phase.RUNNING
    return DriveRow(
        label = when {
            sending -> row.progress.takeIf { it >= 0f }?.let { Lang.format("Downloading… {}%", (it * 100).toInt()) } ?: Lang.t("Downloading…")
            held -> Lang.t("Remove from Drive")
            else -> Lang.t("Download to Drive")
        },
        held = held,
        enabled = !sending,
    ) { if (held) DriveDownloads.takeOut(context, song) else DriveDownloads.download(context, song) }
}

/** What a list offers for Google Drive: whether Drive holds all of its songs, and the sheet that sends them. */
internal class DriveList(val held: Boolean, val onClick: () -> Unit)

/**
 * The [DriveList] of the list [name] with [songs], or null when nothing of it can go to Drive. A
 * playlist or Liked Songs names its [kind] and [id], with which it can be kept in Drive. While
 * more songs still come ([whole] is false) nothing says that Drive holds them all.
 */
@Composable
internal fun rememberDriveList(
    songs: List<SongsModel>, name: String, cover: String = "", kind: String? = null, id: String? = null,
    whole: Boolean = true,
): DriveList? {
    val context = LocalContext.current
    if (songs.none { DriveDownloads.takes(context, it) }) return null
    val held by produceState(false, songs, whole, DriveDownloads.revision.value) {
        value = whole && withContext(Dispatchers.IO) { DriveDownloads.holdsAll(context, songs) }
    }
    return DriveList(held) { DriveDownloads.show(context, songs, kind, id, name, cover, whole) }
}

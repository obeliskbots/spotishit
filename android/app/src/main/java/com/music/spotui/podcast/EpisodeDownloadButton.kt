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

package com.music.spotui.podcast

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedEpisodes
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.SongDownloadButton
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The last answer of [rememberDownloadedEpisodes], so a page opened again starts from it. */
private var lastDownloaded: Set<String> = emptySet()

/** The addresses of the episodes saved on the phone, read again when a download ends or is removed. */
@Composable
internal fun rememberDownloadedEpisodes(): Set<String> {
    val app = LocalContext.current.applicationContext
    val revision by recognitionRevision().collectAsState()
    val saved by produceState(lastDownloaded, revision) {
        value = withContext(Dispatchers.IO) { downloadedEpisodes(app) }.also { lastDownloaded = it }
    }
    return saved
}

/**
 * The download button of the episode [song]. A tap saves it, a tap while it is saved calls the
 * download off, and a tap on a saved one asks before the file is removed.
 */
@Composable
internal fun EpisodeDownloadButton(song: SongsModel, saved: Boolean, modifier: Modifier = Modifier, size: Dp = 28.dp, touch: Dp = 44.dp) {
    val context = LocalContext.current
    var removing by remember(song.url) { mutableStateOf(false) }
    SongDownloadButton(song.url, saved, modifier, size, touch) { underWay ->
        when {
            underWay -> EpisodeDownloads.cancel(song.url)
            saved -> removing = true
            else -> SongPlayer.downloadSong(song, context) { }
        }
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            containerColor = ZiroSurfaceRaised,
            title = { Text(Lang.t("Remove episode from Downloads?"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    DownloadDeletion.remove(context, song) { }
                }) { Text(Lang.t("Remove"), color = ZiroRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { removing = false }) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
            },
        )
    }
}

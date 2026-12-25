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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.drive.DriveStore
import com.music.spotui.ui.screens.CollectionArtwork
import com.music.spotui.ui.screens.songCount
import com.music.spotui.vibes.CoverShape

/** The colour of the Google Drive entry in the Library's coloured rows. */
internal val DriveBlue = Color(0xFF2684FC)

/** The Library's entry for the songs in Google Drive, or null while no account is connected. */
@Composable
internal fun rememberDriveEntry(): LibraryEntry? {
    val state = DriveStore.state(LocalContext.current).collectAsState()
    // The state also changes with every backup; the Library is drawn again only for another entry.
    val entry by remember { derivedStateOf { driveEntry(state.value) } }
    return entry
}

internal fun driveEntry(state: DriveStore.State): LibraryEntry? {
    if (!state.connected) return null
    return LibraryEntry(
        spotifyId = HomeCache.DRIVE_ID,
        name = "Google Drive",
        subtitle = if (state.songs == 0) "No songs yet" else songCount(state.songs),
        coverUri = "",
        isPlaylist = true,
    )
}

/** [entries] with [drive] after the other shortcuts. */
internal fun withDrive(entries: List<LibraryEntry>, drive: LibraryEntry?): List<LibraryEntry> {
    if (drive == null || entries.isEmpty()) return entries
    val at = entries.indexOfFirst { it.spotifyId == HomeCache.CACHED_ID } + 1
    return entries.subList(0, at) + drive + entries.subList(at, entries.size)
}

/** The picture of the Google Drive entry: the mark of Drive. */
@Composable
internal fun DriveCollectionArtwork(modifier: Modifier, radius: Dp, glyphSize: Dp, covers: CoverShape = CoverShape.SOFT) {
    CollectionArtwork(modifier, radius, covers) {
        Canvas(Modifier.size(glyphSize, glyphSize * (DriveMark.HEIGHT / DriveMark.WIDTH))) { driveMark() }
    }
}

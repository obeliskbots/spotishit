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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.music.spotui.library.LibraryFolder
import com.music.spotui.stream.Lang
import androidx.compose.ui.unit.dp

/** The square tile that stands for a folder: an outlined folder on dark grey, [size] across. */
@Composable
fun FolderTile(size: Dp, modifier: Modifier = Modifier, corner: Dp = 4.dp) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(FolderTileColor),
        contentAlignment = Alignment.Center,
    ) {
        FolderMark(size)
    }
}

/** The folder mark for a tile [tile] across. */
@Composable
fun FolderMark(tile: Dp) {
    Icon(MenuGlyphs.Folder, contentDescription = null, tint = FolderMarkColor, modifier = Modifier.size(tile * 0.4f))
}

val FolderTileColor = Color(0xFF282828)
val FolderMarkColor = Color(0xFFB3B3B3)

/** What a folder holds, as its rows say it: "2 playlists", "1 folder", or both. */
fun folderCountText(folder: LibraryFolder): String {
    val playlists = folder.playlists.size
    val folders = folder.folders.size
    val first = if (playlists == 1) Lang.t("1 playlist") else Lang.format("{} playlists", playlists)
    if (folders == 0) return first
    val second = if (folders == 1) Lang.t("1 folder") else Lang.format("{} folders", folders)
    return if (playlists == 0) second else "$first, $second"
}

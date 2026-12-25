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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.music.spotui.ui.theme.ZiroTextSecondary

/** One row of a playlist's option sheet; the same type as the other option sheets' rows. */
internal typealias PlaylistOption = com.music.spotui.ui.components.MenuOption

/**
 * The playlist's option sheet, opened from the options control at the top right of the page, in
 * the layout of the official app's: the cover with the name and owner, a divider, then one row
 * per action with a grey outline mark. The sheet opens to about three fifths of the screen and
 * rises to the top when pulled ([com.music.spotui.ui.components.OptionsMenuSheet]); actions
 * offered by extensions for this [kind] of list follow the app's own.
 */
@Composable
internal fun PlaylistOptionsSheet(
    cover: String,
    title: String,
    subtitle: String,
    options: List<PlaylistOption>,
    extensionUri: String,
    onDismiss: () -> Unit,
    kind: String = "playlist",
) {
    com.music.spotui.ui.components.OptionsMenuSheet(
        onDismiss = onDismiss,
        header = { com.music.spotui.ui.components.MenuSheetHeader(cover, title, subtitle) },
    ) {
        com.music.spotui.ui.components.MenuOptionRows(options, onDismiss)
        com.music.spotui.ui.extensions.OrpheonMenuEntries(
            kind = kind,
            uri = extensionUri,
            title = title,
            subtitle = subtitle,
            onDone = onDismiss,
        )
    }
}

/** The shape of the playlist page's sheets: 12 dp top corners, as in the official app. */
internal val PlaylistSheetShape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)

/** The grabber at the top of the playlist page's sheets: a short grey bar 10 dp below the edge. */
@Composable
internal fun PlaylistSheetHandle() {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = 18.dp)
            .size(width = 36.dp, height = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(ZiroTextSecondary.copy(alpha = 0.55f)),
    )
}

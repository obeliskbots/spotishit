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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.Lang

/**
 * The three dots at the top of a page of settings. They open a sheet with the [options] under the
 * [title] of the page and its [mark].
 */
@Composable
internal fun PageMenu(title: String, mark: @Composable () -> Unit, modifier: Modifier = Modifier, options: @Composable () -> List<MenuOption>) {
    var open by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { open = true },
    ) {
        Icon(Icons.Default.MoreVert, contentDescription = Lang.t("More options"), tint = SettingsLook.Text, modifier = Modifier.size(24.dp))
    }
    if (open) {
        OptionsMenuSheet(onDismiss = { open = false }, header = { MenuSheetHeader(cover = "", title = title, subtitle = "", artwork = mark) }) {
            MenuOptionRows(options()) { open = false }
        }
    }
}

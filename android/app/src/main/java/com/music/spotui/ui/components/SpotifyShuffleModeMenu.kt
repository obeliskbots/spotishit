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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.R
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** What the menus call this mode. */
internal val SpotifyShuffleMode.label: String
    get() = when (this) {
        SpotifyShuffleMode.SMART_SHUFFLE -> "Smart Shuffle"
        SpotifyShuffleMode.SHUFFLE -> "Shuffle"
        else -> "Off"
    }

/**
 * Shuffle button with a dropdown menu to select Off, Shuffle, or Smart Shuffle.
 */
@Composable
fun SpotifyShuffleModeMenu(
    mode: SpotifyShuffleMode,
    onModeChange: (SpotifyShuffleMode) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 29.dp,
    color: Color = Color.Unspecified,
) {
    val inactiveColor = if (color == Color.Unspecified) ZiroTextPrimary else color
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Icon(
            painter = painterResource(
                if (mode == SpotifyShuffleMode.SMART_SHUFFLE) {
                    R.drawable.ic_player_smart_shuffle
                } else {
                    R.drawable.ic_player_shuffle
                },
            ),
            contentDescription = "Spotify shuffle options",
            modifier = Modifier
                .size(size)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true },
            tint = if (mode.isEnabled()) AppPalette else inactiveColor,
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.themedBackground(ZiroSurfaceRaised),
        ) {
            val context = LocalContext.current
            SpotifyShuffleMode.offered(context).forEach { selected ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = selected.label,
                            color = ZiroTextPrimary,
                        )
                    },
                    onClick = {
                        expanded = false
                        onModeChange(selected)
                    },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(
                                if (selected == SpotifyShuffleMode.SMART_SHUFFLE) {
                                    R.drawable.ic_player_smart_shuffle
                                } else {
                                    R.drawable.ic_player_shuffle
                                },
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (selected.isEnabled()) AppPalette else ZiroTextSecondary,
                        )
                    },
                    trailingIcon = if (mode == selected) {
                        {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Selected",
                                modifier = Modifier.size(18.dp),
                                tint = AppPalette,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

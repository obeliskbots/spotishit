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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.music.spotui.ui.theme.AppPalette

/** The cover of Liked Songs: a white heart of [heart] size on violet that ends in the theme's colour. */
@Composable
fun LikedSongsCover(modifier: Modifier, heart: Dp) {
    Box(
        modifier.background(Brush.linearGradient(listOf(Color(0xFF7447F5), Color(0xFF9D79E8), AppPalette.copy(alpha = 0.88f)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(heart), tint = Color.White)
    }
}

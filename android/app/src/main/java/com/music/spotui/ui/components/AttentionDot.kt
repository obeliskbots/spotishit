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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Yellow used for the dot that marks extensions needing the listener. */
val AttentionDotColor = Color(0xFFFFD60A)

/**
 * A small yellow dot that marks something needing the listener, such as an extension without its
 * API key ([com.music.spotui.extensions.ExtensionIssues]). [ring] draws an outline in that colour
 * so the dot stays visible over a picture.
 */
@Composable
fun AttentionDot(modifier: Modifier = Modifier, size: Dp = 9.dp, ring: Color? = null) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(if (ring != null) Modifier.border(2.dp, ring, CircleShape) else Modifier)
            .background(AttentionDotColor, CircleShape),
    )
}

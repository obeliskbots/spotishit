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

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import com.music.spotui.stream.LookUi

/**
 * A background in [color]. Where the chosen style draws raised surfaces as glass or as an
 * outline, the app's two surface colours are drawn that way instead.
 */
fun Modifier.themedBackground(color: Color, shape: Shape = RectangleShape): Modifier =
    LookUi.bg(this, color.value.toLong(), shape)

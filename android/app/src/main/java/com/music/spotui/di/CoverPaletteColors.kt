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

package com.music.spotui.di

import androidx.compose.ui.graphics.Color

/**
 * Three colours taken from cover art by [Palette.extractCoverPalette].
 *
 * [primary] is the vibrant swatch (or the dark vibrant swatch, or the dominant colour when neither exists).
 * [secondary] is the muted swatch (light muted, then dark muted, then dominant).
 * [accent] is the light vibrant swatch (then dark vibrant, vibrant, dominant). Every colour is fully opaque.
 */
data class CoverPaletteColors(
    val primary: Color,
    val secondary: Color,
    val accent: Color,
)

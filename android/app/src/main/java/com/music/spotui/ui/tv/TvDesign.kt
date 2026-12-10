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

package com.music.spotui.ui.tv

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Colour roles for the TV interface.
 *
 * Every role is read from the active Spotishit theme, so a palette, AMOLED mode or Look synced
 * from the phone repaints the TV. Text on artwork stays white because it is drawn over photos;
 * text on themed surfaces uses the theme's text roles.
 */
object TvColors {
    fun background(): Color = ZiroBackground
    fun surface(): Color = ZiroSurface
    fun surfaceRaised(): Color = ZiroSurfaceRaised
    fun text(): Color = ZiroTextPrimary
    fun textMuted(): Color = ZiroTextSecondary
    fun accent(): Color = AppPalette

    /** Readable content colour to draw on top of [accent]. */
    fun onAccent(): Color = if (AppPalette.luminance() > 0.45f) Color(0xFF0C0F11) else Color.White

    /** Spotishit brand red, taken from the application icon. */
    val brandRed = Color(0xFFE3141F)

    /** Deep brand red used for the far end of brand gradients. */
    val brandRedDeep = Color(0xFF5A0610)

    /** Focus ring colour. White reads on every palette and on photos. */
    val focusRing = Color.White

    /**
     * Fill of shortcut tiles and list boxes that sit over photos: a nearly opaque grey, so white
     * text stays readable over bright artwork.
     */
    fun tileFill(): Color = androidx.compose.ui.graphics.lerp(ZiroSurfaceRaised, Color(0xFF3A3A3A), 0.55f).copy(alpha = 0.93f)

    /** [tileFill] while the tile has the focus. */
    fun tileFillFocused(): Color = androidx.compose.ui.graphics.lerp(ZiroSurfaceRaised, Color(0xFF5A5A5A), 0.6f)

    /** Colour of the ring around the profile picture while the paired phone cannot be reached. */
    val phoneOffline = Color(0xFFE5484D)
}

/** Spacing and sizing constants shared by the TV screens (in dp on a 960x540 dp canvas). */
object TvDimens {
    val screenPadding = 40.dp
    val topBarHeight = 76.dp
    val focusRingWidth = 3.dp
    val cardCorner = 10.dp
    val rowSpacing = 16.dp

    /** Height of the pinned Home hero (title, type line and description). */
    val heroHeight = 150.dp
}

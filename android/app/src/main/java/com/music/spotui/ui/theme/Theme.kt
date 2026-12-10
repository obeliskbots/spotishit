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

package com.music.spotui.ui.theme

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.music.spotui.stream.LookUi

/**
 * Corner shapes for Material components, routed through [LookUi.round] so the
 * active Look controls corner radii across the app.
 */
private val ZiroShapes = Shapes(
    extraSmall = LookUi.round(4.dp.value),
    small = LookUi.round(6.dp.value),
    medium = LookUi.round(10.dp.value),
    large = LookUi.round(14.dp.value),
    extraLarge = LookUi.round(18.dp.value),
)

private fun themeScheme(): ColorScheme = darkColorScheme(
    primary = ZiroAccent,
    onPrimary = ZiroBackground,
    primaryContainer = ZiroSurfaceRaised,
    onPrimaryContainer = ZiroTextPrimary,
    secondary = ZiroTextSecondary,
    onSecondary = ZiroBackground,
    secondaryContainer = ZiroSurfaceSoft,
    onSecondaryContainer = ZiroTextPrimary,
    tertiary = ZiroRed,
    onTertiary = ZiroBackground,
    background = ZiroBackground,
    onBackground = ZiroTextPrimary,
    surface = ZiroSurface,
    onSurface = ZiroTextPrimary,
    surfaceVariant = ZiroSurfaceRaised,
    onSurfaceVariant = ZiroTextSecondary,
    surfaceTint = Color.Transparent,
    error = ZiroRed,
    outline = ZiroOutline,
)

/**
 * Applies the Spotishit dark theme, Look shapes and typography, transparent
 * system bars, and default interface font styling to [content].
 */
@Composable
fun SpotuiTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = themeScheme()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = ZiroShapes,
        typography = LookUi.typography(Typography) as Typography,
    ) {
        // Bare Text() reads LocalTextStyle, which MaterialTheme does not derive
        // from Typography, so set the default interface family here.
        ProvideTextStyle(
            value = LocalTextStyle.current.copy(
                fontFamily = Montserrat,
                letterSpacing = (-0.2).sp,
            ),
            content = content,
        )
    }
}

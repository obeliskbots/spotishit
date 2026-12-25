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
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.music.spotui.stream.LookUi

/**
 * Corner shapes for Material components, routed through [LookUi.round] so the
 * active Look controls corner radii across the app.
 */
private fun lookShapes() = Shapes(
    extraSmall = LookUi.round(4.dp.value),
    small = LookUi.round(6.dp.value),
    medium = LookUi.round(10.dp.value),
    large = LookUi.round(14.dp.value),
    extraLarge = LookUi.round(18.dp.value),
)

/** The activity this context belongs to, also when a view was given a wrapped context. */
private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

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
    // Material draws menus, sheets and dialogs in these; its own defaults are a violet grey.
    surfaceBright = ZiroSurfaceSoft,
    surfaceDim = ZiroBackground,
    surfaceContainerLowest = ZiroBackground,
    surfaceContainerLow = ZiroSurface,
    surfaceContainer = ZiroSurfaceRaised,
    surfaceContainerHigh = ZiroSurfaceRaised,
    surfaceContainerHighest = ZiroSurfaceSoft,
    error = ZiroRed,
    outline = ZiroOutline,
)

/**
 * The [spacing] of letters in a line that may end with "…". Android 14 and older measure such a line
 * too narrow when its letters are spaced, and from right to left it is then drawn past the edge of
 * its place, so the letters have no spacing there.
 */
@Composable
internal fun tightened(spacing: TextUnit): TextUnit = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0.sp else spacing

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
    //noinspection RememberReturnType
    remember { AppFonts.load(view.context) }
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.activity()?.window ?: return@SideEffect
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
        // The pages of their own windows are dark. The app's window has light ones too, whose
        // signs App.kt sets, so this is not repeated when the theme is drawn again.
        DisposableEffect(view) {
            val window = view.context.activity()?.window
            if (window != null && view.rootView === window.decorView) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
            onDispose { }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = lookShapes(),
        typography = Typography,
    ) {
        // Bare Text() reads LocalTextStyle, which MaterialTheme does not derive
        // from Typography, so set the default interface family here.
        ProvideTextStyle(
            value = LocalTextStyle.current.copy(
                fontFamily = Montserrat,
                letterSpacing = tightened((-0.2).sp),
            ),
            content = content,
        )
    }
}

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

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.spotui.R

/**
 * Family for body and interface text, built from the static Montserrat
 * regular and bold cuts. The Medium and SemiBold requests resolve to the
 * nearest of those two cuts.
 */
val AppSans: FontFamily = FontFamily(
    Font(R.font.montserrat_regular, weight = FontWeight.Normal),
    Font(R.font.montserrat_regular, weight = FontWeight.Medium),
    Font(R.font.montserrat_bold, weight = FontWeight.SemiBold),
    Font(R.font.montserrat_bold, weight = FontWeight.Bold),
)

/**
 * Family for headings, built from the static Montserrat extra-bold and
 * black cuts. Bold requests use extra-bold and Black requests use black.
 */
val AppTitle: FontFamily = FontFamily(
    Font(R.font.montserrat_extrabold, weight = FontWeight.Bold),
    Font(R.font.montserrat_black, weight = FontWeight.Black),
)

/** The interface family, exposed under its earlier name for existing callers. */
val Montserrat: FontFamily = AppSans

private val base = TextStyle(fontFamily = AppSans)
private val title = TextStyle(fontFamily = AppTitle, fontWeight = FontWeight.Bold)

/**
 * Material typography for the app. Display and headline roles use [AppTitle];
 * title, body and label roles use [AppSans].
 */
val Typography: Typography = Typography(
    displayLarge = title,
    displayMedium = title,
    displaySmall = title,
    headlineLarge = title,
    headlineMedium = title,
    headlineSmall = title,
    titleLarge = base.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.copy(fontWeight = FontWeight.Bold),
    titleSmall = base.copy(fontWeight = FontWeight.Bold),
    bodyLarge = base.copy(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = base,
    bodySmall = base,
    labelLarge = base,
    labelMedium = base,
    labelSmall = base,
)

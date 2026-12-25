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

/** Montserrat for texts of [weight], drawn as heavy as [drawnWeight]. */
internal fun montserratFont(weight: FontWeight, drawnWeight: Int = weight.weight): Font =
    FaceFont(AppFonts.font(AppFonts.DEFAULT), weight, drawnWeight)

/**
 * Montserrat for body and interface text, instanced across standard weights from the single
 * variable font. The Customize editor always uses it, so its own controls stay readable whatever
 * font the listener picks.
 */
internal val MontserratSans: FontFamily = FontFamily(
    montserratFont(FontWeight.Normal, 400),
    montserratFont(FontWeight.Medium, 500),
    montserratFont(FontWeight.SemiBold, 600),
    montserratFont(FontWeight.Bold, 700),
    montserratFont(FontWeight.ExtraBold, 800),
    montserratFont(FontWeight.Black, 900),
)

/**
 * Montserrat for headings, instanced at extra-bold and black. Bold requests use extra-bold (800)
 * and Black requests use black (900).
 */
internal val MontserratTitle: FontFamily = FontFamily(
    montserratFont(FontWeight.Bold, 800),
    montserratFont(FontWeight.ExtraBold, 800),
    montserratFont(FontWeight.Black, 900),
)

/** Family for body and interface text: the font the listener chose, Montserrat by default. */
val AppSans: FontFamily get() = AppFonts.sans

/** Family for headings: the font chosen for them, or the text font. */
val AppTitle: FontFamily get() = AppFonts.title

/** The interface family, exposed under its earlier name for existing callers. */
val Montserrat: FontFamily get() = AppSans

/**
 * Material typography for the app. Display and headline roles use [AppTitle];
 * title, body and label roles use [AppSans].
 */
val Typography: Typography get() = AppFonts.typography()

internal fun typographyOf(base: TextStyle, title: TextStyle): Typography = Typography(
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

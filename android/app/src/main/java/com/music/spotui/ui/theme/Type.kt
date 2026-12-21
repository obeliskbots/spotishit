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
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.spotui.R

/** Builds one weight cut from the shared Montserrat variable font resource. */
@OptIn(ExperimentalTextApi::class)
internal fun montserratFont(weight: FontWeight, axisWeight: Int = weight.weight): Font = Font(
    resId = R.font.montserrat_variable,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(axisWeight)),
)

/**
 * Family for body and interface text, instanced across standard weights from the
 * single Montserrat variable font.
 */
val AppSans: FontFamily = FontFamily(
    montserratFont(FontWeight.Normal, 400),
    montserratFont(FontWeight.Medium, 500),
    montserratFont(FontWeight.SemiBold, 600),
    montserratFont(FontWeight.Bold, 700),
    montserratFont(FontWeight.ExtraBold, 800),
    montserratFont(FontWeight.Black, 900),
)

/**
 * Family for headings, instanced at extra-bold and black from the Montserrat
 * variable font. Bold requests use extra-bold (800) and Black requests use black (900).
 */
val AppTitle: FontFamily = FontFamily(
    montserratFont(FontWeight.Bold, 800),
    montserratFont(FontWeight.ExtraBold, 800),
    montserratFont(FontWeight.Black, 900),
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

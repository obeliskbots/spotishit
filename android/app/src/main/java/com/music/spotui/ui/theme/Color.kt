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

import com.music.spotui.stream.ProviderBridge
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.music.spotui.stream.ThemeStore

/** Base background role, mapped through the active theme palette. */
val ZiroBackground: Color = Color(0xFF182225)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Standard surface role, mapped through the active theme palette. */
val ZiroSurface: Color = Color(0xFF202B2F)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Raised surface role, mapped through the active theme palette. */
val ZiroSurfaceRaised: Color = Color(0xFF2B363A)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Soft surface role, mapped through the active theme palette. */
val ZiroSurfaceSoft: Color = Color(0xFF344044)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Primary text role, mapped through the active theme palette. */
val ZiroTextPrimary: Color = Color(0xFFC8ECFA)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Secondary text role, mapped through the active theme palette. */
val ZiroTextSecondary: Color = Color(0xFF829AA5)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Accent role, mapped through the active theme palette. */
val ZiroAccent: Color = Color(0xFFBEEBFF)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Outline role, mapped through the active theme palette. */
val ZiroOutline: Color = Color(0xFF405158)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/**
 * Highlight and error role, mapped through the active theme palette and
 * adjusted by a connected local-playback plugin while it is active.
 */
val ZiroRed: Color = Color(0xFFFF5364)
    get() {
        val packed = ThemeStore.packed(field.value.toLong())
        return Color(ProviderBridge.current().accentColor(packed).toULong())
    }

/** Background of the application shell, mapped through the active theme palette. */
val AppBackground: Color = Color(0xFF182225)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

/** Background of grid surfaces, mapped through the active theme palette. */
val GridBackground: Color = Color(0xFF2B363A)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

private const val PAGE_GREY = 0xffb3b3b3.toInt()

/** The grey of small text on a page, or the theme's secondary text where that grey can hardly be read: on a light page. */
val PageGrey: Color
    get() = if (ThemeStore.contrast(PAGE_GREY, AppBackground.toArgb()) >= 3) Color(PAGE_GREY) else ZiroTextSecondary

/** Accent colour used for active items and selected controls. */
val AppPalette: Color = Color(0xFFBEEBFF)
    get() = Color(ThemeStore.packed(field.value.toLong()).toULong())

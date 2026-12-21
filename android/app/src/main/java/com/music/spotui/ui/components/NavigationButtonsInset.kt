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

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Pads the bottom and sides by the system's navigation buttons when the phone uses two- or
 * three-button navigation, so controls drawn edge to edge are not covered by them.
 *
 * It uses the tappable-element insets, which cover only system bars that take taps. With gesture
 * navigation the handle does not take taps and the inset is zero, so screens designed to reach
 * the bottom edge keep their layout there.
 */
@Composable
fun Modifier.buttonNavigationPadding(): Modifier =
    windowInsetsPadding(WindowInsets.tappableElement.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))

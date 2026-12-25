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

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Lets a text on one line get smaller, down to [smallest], where it has no room at its [usual] size.
 * A larger text size of the phone makes the text larger but not its smallest size, so that a word
 * which fits at the usual text size is never cut off at a larger one.
 */
@Composable
internal fun shrinkingFrom(usual: TextUnit, smallest: TextUnit, step: TextUnit = 0.5.sp): TextAutoSize {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    return remember(usual, smallest, step, scale) { TextAutoSize.StepBased(minFontSize = smallest / scale, maxFontSize = usual, stepSize = step) }
}

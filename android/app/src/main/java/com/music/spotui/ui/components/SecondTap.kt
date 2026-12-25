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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** How long a control waits for its second tap. */
private const val WAIT_MS = 4_000L

/**
 * A control that takes something away for good acts on its second tap. While [asked] is true, the first
 * tap was made and the control says that another one follows.
 */
class SecondTap {
    var asked by mutableStateOf(false)
        internal set

    /** Runs [act] when this is the second tap. */
    fun tap(act: () -> Unit) {
        if (asked) act()
        asked = !asked
    }
}

/** The [SecondTap] of one control. It forgets a first tap that no second one follows within a few seconds. */
@Composable
fun rememberSecondTap(): SecondTap {
    val taps = remember { SecondTap() }
    LaunchedEffect(taps.asked) {
        if (!taps.asked) return@LaunchedEffect
        delay(WAIT_MS)
        taps.asked = false
    }
    return taps
}

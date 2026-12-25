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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import com.music.spotui.stream.CopiedLabel
import kotlinx.coroutines.delay

/**
 * The label of a control that copies something. After [confirm] it reads "Copied!" for a moment
 * and then shows its own text again, so copying needs no message over the page. Views use
 * [CopiedLabel] for the same.
 */
@Stable
internal class CopyLabel(private val label: String) {
    internal var copies by mutableIntStateOf(0)
        private set
    private var copied by mutableStateOf(false)
    private var ownSize = IntSize.Zero

    /** The English text to show now; the control translates it like any other label. */
    val text: String get() = if (copied) CopiedLabel.TEXT else label

    /** Keeps the control at the size it has with its own text, so its neighbours stay in place. */
    val keepsSize: Modifier = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(
            if (copied) {
                constraints.copy(
                    minWidth = constraints.constrainWidth(ownSize.width),
                    minHeight = constraints.constrainHeight(ownSize.height),
                )
            } else {
                constraints
            },
        )
        if (!copied) ownSize = IntSize(placeable.width, placeable.height)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    /** Shows "Copied!" from now on, for a moment. */
    fun confirm() {
        copied = true
        copies++
    }

    internal suspend fun showAgain() {
        delay(CopiedLabel.SHOWN_MS)
        copied = false
    }
}

/** Remembers the [CopyLabel] of a control that reads [label]. */
@Composable
internal fun rememberCopyLabel(label: String): CopyLabel {
    val state = remember(label) { CopyLabel(label) }
    LaunchedEffect(state, state.copies) { if (state.copies > 0) state.showAgain() }
    return state
}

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

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

/**
 * Makes a row that a tap switches one control for a screen reader: a switch with the row's texts
 * as its name, which is on or off as [checked] says. The switch drawn in the row is then a part of
 * it and gets [partOfRow].
 */
fun Modifier.switchRow(checked: Boolean): Modifier = semantics {
    role = Role.Switch
    toggleableState = ToggleableState(checked)
}

/** Leaves a part out of what a screen reader finds, because the control it belongs to says it. */
fun Modifier.partOfRow(): Modifier = clearAndSetSemantics {}

/** Tells a screen reader whether a chip, or another one of several choices, is the [chosen] one. */
fun Modifier.choice(chosen: Boolean): Modifier = semantics { selected = chosen }

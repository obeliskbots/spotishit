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

package com.music.spotui.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.window.PaneGap
import com.music.spotui.ui.window.WindowLayout

/** The place of the mini player, and of the Catchup bar in its stead: the gaps around it and its height, in dp. */
data class MiniFrame(val side: Float, val bottom: Float, val height: Float) {
    companion object {
        /** The place above the tab bar, as the look chosen in Customize gives it. */
        @Composable
        fun ofLook() = MiniFrame(LookUi.miniSide(13f), LookUi.miniBottom(8f), LookUi.miniHeight(56f))
    }
}

/** The widest a tab bar gets that stands alone, and the space it then leaves at each side. */
private val AloneMaxWidth = 620.dp
private val AloneSide = 32.dp

/** What a mini player on a docked bar leaves free above and below itself, in dp. */
private const val DOCKED_GAP = 4f

/**
 * The bottom bars of a wide window: the tab bar with [songBar], the mini player or the Catchup bar,
 * beside it at the same height. Without a [songBar] the tab bar stands in the middle.
 */
@Composable
internal fun BarsBeside(
    layout: WindowLayout,
    songBar: (@Composable (MiniFrame) -> Unit)?,
    tabBar: @Composable (Modifier) -> Unit,
) {
    val docked = LookUi.navDocked()
    val height = LookUi.barsHeight(56f)
    val lift = LookUi.navLift()
    val start = maxOf(LookUi.navSide(18f).dp, PaneGap)
    val end = maxOf(LookUi.miniSide(13f).dp, PaneGap)
    val below = if (docked) 0.dp else (PaneGap - lift.dp).coerceAtLeast(0.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = below)) {
        val alone = songBar == null
        val tabs = if (alone) minOf(AloneMaxWidth, maxWidth - AloneSide * 2) else maxWidth - start - PaneGap - layout.songBarWidth - end
        LookUi.wideBar(tabs.value)
        Row(
            horizontalArrangement = if (alone) Arrangement.Center else Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.fillMaxWidth().then(if (alone) Modifier else Modifier.padding(start = start, end = end)),
        ) {
            tabBar(Modifier.height((height + lift).dp).width(tabs))
            if (songBar != null) {
                val frame = if (docked) {
                    MiniFrame(0f, DOCKED_GAP, height - DOCKED_GAP * 2)
                } else {
                    MiniFrame(0f, lift, height)
                }
                Box(Modifier.width(layout.songBarWidth)) { songBar(frame) }
            }
        }
    }
}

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
package com.music.spotui.ui.extensions

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp

/**
 * Holds a store page that scrolls under the status bar and, once the page has moved away from its
 * top, draws a band in [color] behind the status bar with a short fade below it, so rows passing
 * under the clock and the system icons do not run into them. At the top of the page the band is
 * not drawn: the page's own header already leaves room for the status bar there.
 *
 * The distance is followed through nested scrolling, so any vertical list inside [content] counts.
 * [resetKey] marks a new page (another tab or category), which always starts at its top.
 */
@Composable
internal fun StoreStatusScrim(
    color: Color,
    resetKey: Any?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    val scrollTotal = remember { floatArrayOf(0f) }
    LaunchedEffect(resetKey) {
        scrollTotal[0] = 0f
        shown = false
    }
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // A downward drag the list could not use means it rests at its top, which also
                // corrects any drift in the running total.
                val next = if (available.y > 0f) 0f else (scrollTotal[0] - consumed.y).coerceAtLeast(0f)
                scrollTotal[0] = next
                val shouldShow = next > 1f
                if (shouldShow != shown) shown = shouldShow
                return Offset.Zero
            }
        }
    }
    Box(modifier.nestedScroll(connection)) {
        content()
        StoreStatusBand(shown = shown, color = color)
    }
}

@Composable
private fun StoreStatusBand(shown: Boolean, color: Color) {
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(160),
        label = "store status band",
    )
    if (alpha <= 0f) return
    val fadeBrush = remember(color) { Brush.verticalGradient(listOf(color, Color.Transparent)) }
    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                this.alpha = alpha
                // The status bar fill and the 12 dp fade below it are stacked vertically without
                // overlap, so modulating alpha directly avoids allocating an offscreen surface.
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(color),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(12.dp)
                .background(fadeBrush),
        )
    }
}

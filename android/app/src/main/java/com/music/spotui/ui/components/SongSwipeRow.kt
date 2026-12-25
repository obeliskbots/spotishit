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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.PlaybackSwipe

/**
 * A song row that a swipe to the right adds to the queue. [QueueSwipe] holds the rules of the
 * gesture. While the row is in place only the row itself is composed; the green strip behind it
 * exists for the length of a swipe.
 */
@Composable
fun SongSwipeRow(
    onAddToQueue: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val swipe = remember { QueueSwipe() }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val action by rememberUpdatedState(onAddToQueue)
    Box(
        Modifier
            .clipToBounds()
            .pointerInput(swipe) {
                detectQueueSwipe(swipe, scope, view) {
                    action()
                    PlaybackSwipe.accepted()
                }
            },
    ) {
        if (swipe.active) QueueStrip(swipe)
        Row(Modifier.graphicsLayer { translationX = swipe.offset }, content = content)
    }
}

/** The strip that a swiped row uncovers, with the queue mark moving towards its middle. */
@Composable
private fun BoxScope.QueueStrip(swipe: QueueSwipe) {
    Box(
        Modifier
            .matchParentSize()
            .drawWithContent { clipRect(right = swipe.offset) { this@drawWithContent.drawContent() } }
            .background(Color(0xff1ed760)),
        contentAlignment = Alignment.CenterStart,
    ) {
        Icon(
            imageVector = MenuGlyphs.AddToQueue,
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer {
                    // From the edge of the row to the middle of the fully opened strip.
                    val opened = if (swipe.limit > 0f) swipe.offset / swipe.limit else 0f
                    translationX = opened * (swipe.limit - size.width) / 2f
                },
        )
    }
}

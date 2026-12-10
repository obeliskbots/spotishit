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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.PlaybackSwipe

/**
 * A song row that can be swiped to add the song to the queue.
 *
 * The gesture handling and the row layout are provided by [PlaybackSwipe.row].
 * [onAddToQueue] runs when the queue swipe is confirmed. [onReloadAndPlay] is
 * part of the shipped signature and is not used by this build.
 */
@Composable
fun SongSwipeRow(
    onAddToQueue: () -> Unit,
    onReloadAndPlay: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    PlaybackSwipe.row(onAddToQueue, content, currentComposer, 0)
}

/**
 * Background revealed behind a swiped row, with the cue icon and label at
 * the leading edge. The fill is the shared [PlaybackSwipe.cueBrush] in both
 * directions, as in the shipped build. Start-to-end swipes offer the queue
 * action, end-to-start swipes offer reloading the web player; the direction
 * only selects the icon and label.
 */
@Composable
fun SwipeActionBackground(startToEnd: Boolean) {
    val brush = PlaybackSwipe.cueBrush() as Brush
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(brush)
            .padding(horizontal = 22.dp, vertical = 0.dp),
        contentAlignment = PlaybackSwipe.cueAlignment(Alignment) as Alignment,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (startToEnd) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.List,
                    contentDescription = "Add to queue",
                    modifier = Modifier.size(28.dp),
                    tint = Color.White,
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Reload web player",
                    modifier = Modifier.size(28.dp),
                    tint = Color.White,
                )
            }
            Text(
                text = "",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
        }
    }
}

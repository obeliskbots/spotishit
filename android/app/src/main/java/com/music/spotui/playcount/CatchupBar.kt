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

package com.music.spotui.playcount

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.CatchupPink
import com.music.spotui.ui.components.CatchupViolet
import com.music.spotui.ui.components.GlyphCircle
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/**
 * Takes the mini player's place while Spotify Catchup sends a play (see
 * [SpotifyCatchup.Snapshot.active]). It has the mini player's size and shape and shows the song
 * being sent, what Catchup does now, the song's progress as a thin line along the bottom and a
 * Stop button. A tap elsewhere opens the Catchup page through [onOpen].
 *
 * The progress line reads its animated value only while drawing, so the once-a-second updates
 * from Catchup redraw the line without recomposing the row.
 */
@Composable
fun CatchupBar(snapshot: SpotifyCatchup.Snapshot, onOpen: () -> Unit) {
    val running = snapshot.running
    val title = running?.title?.takeIf { it.isNotBlank() } ?: "Spotify Catchup"
    val number = running?.number ?: snapshot.sessionNumber
    val total = running?.total ?: snapshot.sessionTotal
    val count = if (total > 1 && number > 0) " · $number of $total" else ""
    val line = when {
        running != null && running.playing -> "Catching up on Spotify$count"
        running != null -> "Starting on Spotify$count"
        else -> snapshot.status.ifBlank { "Opening Spotify" } +
            if (total > 0) " · " + SpotifyCatchup.plays(total) else ""
    }
    val target = if (running != null && running.targetMs > 0L) {
        (running.heardMs.toFloat() / running.targetMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    // Catchup publishes about once a second; a linear second-long move keeps the line steady.
    val progress by animateFloatAsState(target, tween(durationMillis = 1_000, easing = LinearEasing), label = "catchup")

    val shape = LookUi.miniShape(LookUi.round(10f)) as Shape
    val side = LookUi.miniSide(13f).dp
    Box(
        modifier = Modifier
            .padding(start = side, end = side, bottom = LookUi.miniBottom(8f).dp)
            .fillMaxWidth()
            .height(LookUi.miniHeight(56f).dp)
            .clip(shape)
            .background(GridBackground)
            .drawBehind {
                // A faint tint from the Catchup colours on the left, behind the cover.
                drawRect(
                    Brush.horizontalGradient(
                        0f to CatchupViolet.copy(alpha = 0.22f),
                        0.55f to Color.Transparent,
                    ),
                )
                val stroke = 2.dp.toPx()
                drawRect(
                    color = Color.White.copy(alpha = 0.12f),
                    topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - stroke),
                    size = androidx.compose.ui.geometry.Size(size.width, stroke),
                )
                drawRect(
                    color = CatchupPink,
                    topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - stroke),
                    size = androidx.compose.ui.geometry.Size(size.width * progress, stroke),
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onOpen,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = LookUi.miniInset(9f).dp),
        ) {
            if (running != null && running.cover.isNotBlank()) {
                ResilientArtworkImage(
                    url = running.cover,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
                    highRes = false,
                    compact = true,
                    contentDescription = "",
                )
            } else {
                GlyphCircle("spark", Brush.linearGradient(listOf(CatchupViolet, CatchupPink)), 40.dp)
            }
            Spacer(Modifier.width(10.dp))
            Column(
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
            ) {
                Text(
                    text = title,
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(CatchupPink),
                    )
                    Text(
                        text = line,
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.SansSerif,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = "Stop",
                color = ZiroTextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .clickable(role = Role.Button) { stop() }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

/** Stops the catch-up now and says when Catchup tries again. */
private fun stop() {
    SpotifyCatchup.pause()
    AppNotice.show(
        "Spotify Catchup stopped. It tries again in a few hours.",
        AppNoticeKind.INFO,
        5_000L,
        "Open",
        Runnable { SpotifyCatchup.open() },
    )
}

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

package com.music.spotui.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.QueueActions
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.OFFLINE_UNAVAILABLE_ALPHA
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.awaitDecorStep
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberAnimationsActive
import com.music.spotui.ui.theme.AppPalette

private val HandleColor = Color(0xFF7A7A7A)

/**
 * The height of a song in the queue: that of its cover, or of its two lines when the text is large.
 * All songs have the same one, because a drag is counted in rows.
 */
@Composable
internal fun queueRowHeight(): Dp = with(LocalDensity.current) { maxOf(64.dp, TitleLine.toDp() + ArtistLine.toDp() + 9.dp) }

private val TitleLine = 20.sp
private val ArtistLine = 18.sp

/** A row the queue shows after the song playing: added by hand ([ticket] > 0) or from the context. */
internal data class QueueRow(val song: SongsModel, val ticket: Long, val position: Int) {
    val key: String get() = if (ticket > 0) "q$ticket" else "c$position:${song.id}"
}

/**
 * Removes the chosen rows. The rows of the context go first and from the end, because each removed
 * row moves the ones after it, and those added by hand stand before all of them.
 */
internal fun removeQueueRows(byHand: List<QueueRow>, context: List<QueueRow>) {
    context.sortedByDescending { it.position }.forEach { QueueActions.removeUpcoming(it.song, it.position) }
    byHand.forEach { PlaybackQueue.removeManual(it.ticket) }
}

/** The line above a part of the queue, with the shuffle mark when its songs are [shuffled]. */
@Composable
internal fun QueueSection(title: String, shuffled: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 16.dp, end = 8.dp),
    ) {
        if (shuffled) {
            Icon(
                painterResource(R.drawable.ic_player_shuffle),
                contentDescription = null,
                tint = QueueMuted,
                modifier = Modifier.padding(end = 4.dp).size(14.dp),
            )
        }
        Text(title, color = QueueMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        action()
    }
}

/** A word at the end of a [QueueSection] that does something with its songs. */
@Composable
internal fun QueueSectionAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/**
 * A song that plays later. [checked] is null unless the queue is being edited, [lifted] is how far
 * the row was moved while a finger drags it, and [handle] makes the lines at its end drag it.
 */
@Composable
internal fun QueueUpcomingRow(
    song: SongsModel,
    checked: Boolean?,
    lifted: Float?,
    handle: Modifier?,
    offlineUnavailable: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .zIndex(if (lifted != null) 1f else 0f)
            .graphicsLayer { translationY = lifted ?: 0f }
            .background(if (lifted != null) QueueTileColor else Color.Transparent),
    ) {
        QueueTrackRow(
            song = song,
            titleColor = Color.White,
            offlineUnavailable = offlineUnavailable,
            leading = { if (checked != null) CheckCircle(checked) },
            onClick = onClick,
        ) {
            if (handle != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(48.dp)
                        .then(handle)
                        .semantics { contentDescription = Lang.format("Drag to move {}", song.title) },
                ) { Icon(MenuGlyphs.Handle, contentDescription = null, tint = HandleColor, modifier = Modifier.size(24.dp)) }
            }
        }
    }
}

/**
 * What a screen reader offers in place of dragging the row at [at] of a section of [size] songs;
 * [move] receives the row's new place.
 */
internal fun queueMoves(at: Int, size: Int, move: (to: Int) -> Unit): List<CustomAccessibilityAction> = buildList {
    if (at > 0) add(CustomAccessibilityAction(Lang.t("Move up")) { move(at - 1); true })
    if (at in 0 until size - 1) add(CustomAccessibilityAction(Lang.t("Move down")) { move(at + 1); true })
}

/** A song of the queue. [playing] is null for a song that is not the current one. */
@Composable
internal fun QueueTrackRow(
    song: SongsModel,
    titleColor: Color,
    playing: Boolean? = null,
    offlineUnavailable: Boolean = false,
    leading: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val contentAlpha = if (offlineUnavailable) OFFLINE_UNAVAILABLE_ALPHA else 1f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(queueRowHeight())
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp),
    ) {
        leading()
        ResilientArtworkImage(
            url = song.coverUri,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(QueueTileColor)
                .graphicsLayer { alpha = contentAlpha },
            highRes = false,
            compact = true,
            contentDescription = "",
        )
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp).graphicsLayer { alpha = contentAlpha }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (playing == true) {
                    PlayingBars(titleColor)
                    Spacer(Modifier.width(6.dp))
                }
                Text(Lang.name(song.title), color = titleColor, fontSize = 16.sp, lineHeight = TitleLine, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                if (song.explicit) ExplicitMark()
                if (song.singer.isNotBlank()) {
                    Text(Lang.name(song.singer), color = QueueMuted, fontSize = 14.sp, lineHeight = ArtistLine, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        trailing()
    }
}

@Composable
private fun ExplicitMark() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(end = 6.dp).size(14.dp).clip(RoundedCornerShape(2.dp)).background(QueueMuted),
    ) { Text("E", color = Color.Black, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold) }
}

/** The circle before a song while the queue is edited, filled when the song is chosen. */
@Composable
private fun CheckCircle(checked: Boolean) {
    val accent = Color(AppPalette.toArgb())
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(end = 12.dp)
            .size(24.dp)
            .clip(CircleShape)
            .background(if (checked) accent else Color.Transparent)
            .border(2.dp, if (checked) accent else QueueMuted, CircleShape),
    ) {
        if (checked) CheckGlyph(Color.Black)
    }
}

/** Three bars that move while the song plays. */
@Composable
private fun PlayingBars(color: Color) {
    val active = rememberAnimationsActive()
    val moved = remember { mutableFloatStateOf(0f) }
    if (active) LaunchedEffect(Unit) {
        while (true) awaitDecorStep { now -> moved.floatValue = now / 1_000_000L % 900L / 900f }
    }
    Canvas(modifier = Modifier.size(width = 14.dp, height = 14.dp).redrawnAlone()) {
        val w = size.width / 5f
        val phase = if (active) moved.floatValue else null
        for (i in 0 until 3) {
            val h = if (phase != null) {
                val t = (phase + i * 0.33f) % 1f
                size.height * (0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin(t * Math.PI)).toFloat())
            } else {
                size.height * (if (i == 1) 0.85f else if (i == 0) 0.45f else 0.65f)
            }
            drawRoundRect(color, topLeft = Offset(i * 2 * w, size.height - h), size = Size(w, h), cornerRadius = CornerRadius(w / 3, w / 3))
        }
    }
}

/** A check mark for selected rows. */
@Composable
private fun CheckGlyph(color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val stroke = 2.2.dp.toPx()
        drawLine(color, Offset(size.width * 0.12f, size.height * 0.52f), Offset(size.width * 0.4f, size.height * 0.8f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.4f, size.height * 0.8f), Offset(size.width * 0.9f, size.height * 0.22f), stroke, StrokeCap.Round)
    }
}

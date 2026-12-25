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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.stream.Lang
import com.music.spotui.ui.drive.driveGlyph
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.launch

/*
 * Download marks for list headers and track rows, drawn after the download buttons in BitChord
 * (GPL-3.0, credited in NOTICE.md): a thin ring around a bare arrow that fills with the progress,
 * a done mark and an error mark. The state comes from DownloadActivity, so the marks keep moving
 * while the download panel is hidden. Animations that repeat run only while a download runs.
 */

/** Amber used for failed downloads; distinct from the accent so a failure reads as a warning. */
private val FailedAmber = Color(0xFFFFB86B)

private enum class ListPhase { IDLE, RUNNING, DONE, ERROR }

/**
 * The download button of a playlist, album or Liked Songs header. Idle it shows an arrow in a
 * faint ring; while the panel saves [songs] the ring fills with the list's progress and the
 * arrow drops in a loop; a saved list shows the done mark, and a list download that ended with
 * failures shows the error mark until it is retried. [downloaded] is the screen's own check of
 * the saved files. [onClick] opens the download panel. [ringAlpha] is the strength of the idle
 * ring relative to the arrow. [inDrive] makes it the button for Google Drive, which has the outline
 * of Drive's mark in place of the arrow and of the done mark.
 */
@Composable
fun ListDownloadButton(
    songs: List<SongsModel>,
    downloaded: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    idleTint: Color = ZiroTextSecondary,
    accent: Color = ZiroRed,
    ringAlpha: Float = 0.55f,
    inDrive: Boolean = false,
) {
    val batch = (if (inDrive) DriveDownloads.board else DownloadActivity).batch.value
    val urls = remember(songs) { songs.mapNotNullTo(HashSet(songs.size)) { song -> song.url.takeIf { it.isNotBlank() } } }
    val mine = remember(batch?.urls, urls) { batch != null && covers(batch.urls, urls) }
    val phase = when {
        mine && batch!!.active -> ListPhase.RUNNING
        mine && batch!!.failed > 0 && !downloaded -> ListPhase.ERROR
        downloaded || (mine && batch!!.total > 0 && batch.saved >= batch.total) -> ListPhase.DONE
        else -> ListPhase.IDLE
    }
    val fraction = if (phase == ListPhase.RUNNING) batch!!.fraction else 0f
    val tint by animateColorAsState(
        when (phase) {
            ListPhase.IDLE -> idleTint
            ListPhase.RUNNING, ListPhase.DONE -> accent
            ListPhase.ERROR -> FailedAmber
        },
        tween(300),
        label = "download tint",
    )
    val seen = rememberSeen()
    val description = when (phase) {
        ListPhase.RUNNING -> Lang.format("Downloading… {}%", (fraction * 100).toInt())
        ListPhase.DONE -> Lang.t("Downloaded")
        ListPhase.ERROR -> Lang.t("Some downloads failed")
        ListPhase.IDLE -> contentDescription
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = description }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        AnimatedContent(
            targetState = phase,
            transitionSpec = {
                (fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.55f, stiffness = 420f), initialScale = 0.6f))
                    .togetherWith(fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.8f))
            },
            label = "list download",
        ) { shown ->
            when (shown) {
                ListPhase.IDLE -> Canvas(Modifier.size(size)) {
                    val stroke = strokeFor(this.size.minDimension)
                    ring(tint.copy(alpha = ringAlpha * tint.alpha), stroke)
                    if (inDrive) driveOutline(tint) else arrow(tint, center, this.size.minDimension * 0.34f, stroke)
                }
                ListPhase.RUNNING -> RunningRing(size, fraction, tint, dropArrow = !inDrive, inDrive = inDrive)
                ListPhase.DONE -> if (inDrive) Canvas(Modifier.size(size)) {
                    ring(tint, strokeFor(this.size.minDimension))
                    driveOutline(tint)
                } else DoneMark(size, tint, animateIn = remember { seen.value })
                ListPhase.ERROR -> Canvas(Modifier.size(size)) {
                    val stroke = strokeFor(this.size.minDimension)
                    ring(tint, stroke)
                    alert(tint, center, this.size.minDimension * 0.4f, stroke)
                }
            }
        }
    }
}

/**
 * The download button of one song or episode: an arrow in a faint ring, a filling ring while the
 * file is saved, the faint ring with a paler arrow while it waits for a connection, the done mark
 * when it is on the phone ([saved]) and the error mark after a failure. [onClick] receives whether
 * the download is under way (running or waiting).
 */
@Composable
internal fun SongDownloadButton(
    url: String,
    saved: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    touch: Dp = 44.dp,
    onClick: (underWay: Boolean) -> Unit,
) {
    val row = DownloadActivity.row(url).value
    val mark = when (row?.phase) {
        DownloadBoard.Phase.QUEUED -> RowMark.QUEUED
        DownloadBoard.Phase.RUNNING -> RowMark.RUNNING
        DownloadBoard.Phase.DONE -> RowMark.SAVED
        DownloadBoard.Phase.FAILED -> if (saved) RowMark.SAVED else RowMark.FAILED
        null -> if (saved) RowMark.SAVED else null
    }
    val seen = rememberSeen()
    val accent = ZiroRed
    val idle = ZiroTextSecondary
    val description = when (mark) {
        RowMark.QUEUED -> Lang.t("Waiting to download")
        RowMark.RUNNING -> row?.progress?.takeIf { it >= 0f }?.let { Lang.format("Downloading… {}%", (it * 100).toInt()) } ?: Lang.t("Downloading")
        RowMark.SAVED -> Lang.t("Downloaded")
        RowMark.FAILED -> Lang.t("Download failed")
        null -> Lang.t("Download")
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(touch)
            .clip(CircleShape)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button) { onClick(mark == RowMark.QUEUED || mark == RowMark.RUNNING) },
    ) {
        AnimatedContent(
            targetState = mark,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.7f)).togetherWith(fadeOut(tween(120)))
            },
            label = "song download",
        ) { shown ->
            when (shown) {
                null, RowMark.QUEUED -> Canvas(Modifier.size(size)) {
                    val strength = if (shown == null) 1f else 0.55f
                    val stroke = strokeFor(this.size.minDimension)
                    ring(idle.copy(alpha = idle.alpha * strength), stroke)
                    arrow(idle.copy(alpha = idle.alpha * strength), center, this.size.minDimension * 0.34f, stroke)
                }
                RowMark.RUNNING -> RunningRing(size, row?.progress ?: -1f, accent, dropArrow = false)
                RowMark.SAVED -> DoneMark(size, accent, animateIn = remember { seen.value })
                RowMark.FAILED -> Canvas(Modifier.size(size)) {
                    val stroke = strokeFor(this.size.minDimension)
                    ring(FailedAmber, stroke)
                    alert(FailedAmber, center, this.size.minDimension * 0.4f, stroke)
                }
            }
        }
    }
}

private enum class RowMark { QUEUED, RUNNING, SAVED, FAILED }

/**
 * The download mark on a track row: a faint ring while the song waits in the download panel's
 * queue, a filling ring while it is saved (spinning while its size is not known yet), a check
 * that pops in when it finishes, and an amber mark when it failed. A song saved earlier shows
 * the check when [isDownloaded] is true. Nothing is drawn for other songs. [board] says how far
 * each song is.
 */
@Composable
fun TrackDownloadMark(
    url: String,
    isDownloaded: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    board: DownloadBoard = DownloadActivity,
) {
    val row = board.row(url).value
    val mark = when (row?.phase) {
        DownloadBoard.Phase.QUEUED -> RowMark.QUEUED
        DownloadBoard.Phase.RUNNING -> RowMark.RUNNING
        DownloadBoard.Phase.DONE -> RowMark.SAVED
        DownloadBoard.Phase.FAILED -> if (isDownloaded) RowMark.SAVED else RowMark.FAILED
        null -> if (isDownloaded) RowMark.SAVED else null
    } ?: return
    val seen = rememberSeen()
    val accent = ZiroRed
    val idle = ZiroTextSecondary
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription = when (mark) {
                    RowMark.QUEUED -> Lang.t("Waiting to download")
                    RowMark.RUNNING -> Lang.t("Downloading")
                    RowMark.SAVED -> Lang.t("Downloaded")
                    RowMark.FAILED -> Lang.t("Download failed")
                }
            },
    ) {
        AnimatedContent(
            targetState = mark,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.7f))
                    .togetherWith(fadeOut(tween(120)))
            },
            label = "row download",
        ) { shown ->
            when (shown) {
                RowMark.QUEUED -> Canvas(Modifier.size(size)) {
                    val stroke = strokeFor(this.size.minDimension)
                    ring(idle.copy(alpha = 0.45f), stroke)
                    arrow(idle.copy(alpha = 0.6f), center, this.size.minDimension * 0.36f, stroke)
                }
                RowMark.RUNNING -> RunningRing(size, row?.progress ?: -1f, accent, dropArrow = false)
                RowMark.SAVED -> SavedCheck(size, animateIn = remember { seen.value })
                RowMark.FAILED -> Canvas(Modifier.size(size)) {
                    val stroke = strokeFor(this.size.minDimension)
                    ring(FailedAmber, stroke)
                    alert(FailedAmber, center, this.size.minDimension * 0.44f, stroke)
                }
            }
        }
    }
}

/**
 * A ring that fills to [progress] (0 to 1) around an arrow. Below 0 the size is not known and a
 * short arc turns instead. With [dropArrow] the arrow moves down and fades in a loop. On the way to
 * Google Drive ([inDrive]) its mark takes the place of the arrow.
 */
@Composable
private fun RunningRing(size: Dp, progress: Float, color: Color, dropArrow: Boolean, inDrive: Boolean = false) {
    val known = progress >= 0f
    val shown = animateFloatAsState(
        if (known) progress.coerceIn(0.02f, 1f) else 0.02f,
        tween(300),
        label = "download progress",
    )
    val clock = rememberStepClock(!known || dropArrow)
    Canvas(Modifier.size(size).redrawnAlone()) {
        val side = this.size.minDimension
        val stroke = strokeFor(side)
        ring(color.copy(alpha = 0.22f * color.alpha), stroke)
        if (known) {
            arc(color, -90f, 360f * shown.value, stroke)
        } else {
            rotate(360f * (clock?.turn(1100) ?: 0f)) { arc(color, -90f, 80f, stroke) }
        }
        if (dropArrow && clock != null) {
            val drop = FastOutSlowInEasing.transform(clock.turn(1300))
            val travel = side * 0.07f
            val alpha = when {
                drop < 0.15f -> drop / 0.15f
                drop > 0.8f -> (1f - drop) / 0.2f
                else -> 1f
            }
            val y = center.y - travel + drop * travel * 2f
            arrow(color.copy(alpha = color.alpha * alpha), Offset(center.x, y), side * 0.32f, stroke)
        } else if (inDrive) {
            driveOutline(color)
        } else {
            arrow(color, center, side * 0.36f, stroke)
        }
    }
}

/** The done mark of a list: a check over a bar, drawn in when [animateIn] is true. */
@Composable
private fun DoneMark(size: Dp, color: Color, animateIn: Boolean) {
    val drawn = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(Unit) { if (drawn.value < 1f) drawn.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) }
    Canvas(Modifier.size(size)) {
        val side = this.size.minDimension
        val stroke = strokeFor(side) * 1.1f
        val bar = side * 0.22f
        tick(color, center + Offset(0f, -side * 0.06f), side * 0.48f, stroke, drawn.value)
        val barDrawn = ((drawn.value - 0.55f) / 0.45f).coerceIn(0f, 1f)
        if (barDrawn > 0f) {
            val y = center.y + bar
            val half = side * 0.24f * barDrawn
            drawLine(color, Offset(center.x - half, y), Offset(center.x + half, y), stroke, StrokeCap.Round)
        }
    }
}

/** The check of a saved track in the accent colour; it pops in and draws its tick when [animateIn] is true. */
@Composable
private fun SavedCheck(size: Dp, animateIn: Boolean) {
    val pop = remember { Animatable(if (animateIn) 0.3f else 1f) }
    val drawn = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (pop.value < 1f) {
            launch { pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 520f)) }
            launch { drawn.animateTo(1f, tween(360, delayMillis = 90, easing = FastOutSlowInEasing)) }
        }
    }
    val cut = AppBackground
    val accent = ZiroAccent
    Canvas(Modifier.size(size)) {
        val side = this.size.minDimension
        scale(pop.value) {
            drawCircle(accent, radius = side * 0.44f, center = center)
            tick(cut, center + Offset(0f, side * 0.02f), side * 0.5f, max(side * 0.11f, 1.4.dp.toPx()), drawn.value)
        }
    }
}

/** True once the composable has drawn its first frame; used to skip intro animations on first display. */
@Composable
private fun rememberSeen(): MutableState<Boolean> {
    val seen = remember { mutableStateOf(false) }
    SideEffect { seen.value = true }
    return seen
}

/** Whether the panel's batch covers the screen's songs: most of them, allowing for songs added since. */
private fun covers(batch: Set<String>, screen: Set<String>): Boolean {
    if (batch.isEmpty() || screen.isEmpty()) return false
    var inside = 0
    for (url in screen) if (url in batch) inside++
    return inside > 0 && inside * 10 >= screen.size * 9
}

/** The outline of Google Drive's mark in the middle of a ring, a little finer than the ring. */
private fun DrawScope.driveOutline(color: Color) {
    val side = size.minDimension
    driveGlyph(Offset(center.x, center.y - side * 0.02f), side * 0.44f, color, strokeFor(side) * 0.8f)
}

private fun DrawScope.strokeFor(side: Float): Float = max(1.5.dp.toPx(), side * 0.065f)

private fun DrawScope.ringBounds(stroke: Float): Pair<Offset, Size> {
    val side = size.minDimension
    val diameter = side * 0.78f - stroke
    val topLeft = Offset(center.x - diameter / 2f, center.y - diameter / 2f)
    return topLeft to Size(diameter, diameter)
}

private fun DrawScope.ring(color: Color, stroke: Float) {
    val (topLeft, box) = ringBounds(stroke)
    drawArc(color, 0f, 360f, false, topLeft, box, style = Stroke(stroke))
}

private fun DrawScope.arc(color: Color, start: Float, sweep: Float, stroke: Float) {
    val (topLeft, box) = ringBounds(stroke)
    drawArc(color, start, sweep, false, topLeft, box, style = Stroke(stroke, cap = StrokeCap.Round))
}

/** A bare downward arrow [height] tall centred on [at]. */
private fun DrawScope.arrow(color: Color, at: Offset, height: Float, stroke: Float) {
    val top = at.y - height / 2f
    val bottom = at.y + height / 2f
    val wing = height * 0.42f
    drawLine(color, Offset(at.x, top), Offset(at.x, bottom), stroke, StrokeCap.Round)
    drawLine(color, Offset(at.x - wing, bottom - wing), Offset(at.x, bottom), stroke, StrokeCap.Round)
    drawLine(color, Offset(at.x + wing, bottom - wing), Offset(at.x, bottom), stroke, StrokeCap.Round)
}

/** A tick [width] wide centred on [at], drawn up to [drawn] (0 to 1) of its length. */
private fun DrawScope.tick(color: Color, at: Offset, width: Float, stroke: Float, drawn: Float) {
    if (drawn <= 0f) return
    val a = Offset(at.x - width * 0.46f, at.y + width * 0.02f)
    val b = Offset(at.x - width * 0.14f, at.y + width * 0.32f)
    val c = Offset(at.x + width * 0.5f, at.y - width * 0.3f)
    val first = hypot(b.x - a.x, b.y - a.y)
    val second = hypot(c.x - b.x, c.y - b.y)
    val length = (first + second) * drawn.coerceIn(0f, 1f)
    if (length <= first) {
        drawLine(color, a, a + (b - a) * (length / first), stroke, StrokeCap.Round)
    } else {
        drawLine(color, a, b, stroke, StrokeCap.Round)
        drawLine(color, b, b + (c - b) * ((length - first) / second), stroke, StrokeCap.Round)
    }
}

/** An exclamation mark [height] tall centred on [at]. */
private fun DrawScope.alert(color: Color, at: Offset, height: Float, stroke: Float) {
    val top = at.y - height / 2f
    drawLine(color, Offset(at.x, top), Offset(at.x, at.y + height * 0.12f), stroke, StrokeCap.Round)
    drawCircle(color, radius = stroke * 0.62f, center = Offset(at.x, at.y + height * 0.42f))
}

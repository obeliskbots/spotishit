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
package com.music.spotui.podcast.npv

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SleepTimer
import com.music.spotui.stream.SoundFx
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.verticalFadingEdges
import com.music.spotui.ui.navigation.showRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Background of the cards under the player for an episode. */
private val CardColor = Color(0x47000000)
private val SheetColor = Color(0xFF1C1C1C)
private val Subdued = Color(0xFFB3B3B3)
private val Unread = Color.White.copy(alpha = 0.42f)

/**
 * The playback position of the episode, extrapolated locally every [intervalMs] while playing and
 * resynced from [SongPlayer] on state/position changes and every 5 s to correct drift. While
 * paused, the loop stops and updates only when [SongPlayer.positionMs] or [playing] changes.
 */
@Composable
private fun rememberEpisodePosition(playing: Boolean, intervalMs: Long = 90L): Long {
    val clock = remember { com.music.spotui.ui.components.PlaybackProgressClock() }
    var position by remember {
        mutableLongStateOf(com.music.spotui.podcast.InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition().coerceAtLeast(0L)))
    }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(playing)
    fun publish(now: Long = android.os.SystemClock.uptimeMillis()) {
        val next = com.music.spotui.podcast.InsertedAds.toCatalogMs(clock.positionAt(now))
        if (next != position) position = next
    }
    LaunchedEffect(clock) {
        SongPlayer.positionMs.collect {
            clock.syncFromPlayer(playingNow)
            publish()
        }
    }
    LaunchedEffect(playing, intervalMs) {
        clock.syncFromPlayer(playing)
        publish()
        while (playing) {
            com.music.spotui.ui.components.visibleDelay(intervalMs)
            val now = android.os.SystemClock.uptimeMillis()
            if (clock.needsDriftResync(now, 5_000L)) {
                clock.syncFromPlayer(playing, now)
            }
            publish(now)
        }
    }
    return position
}

/**
 * The episode's read-along transcript, shown in place of the cover. The spoken words are white
 * and the rest dimmed; the list keeps the line being spoken in view unless the listener is
 * scrolling it, and a tap on a line plays from there.
 */
@Composable
fun EpisodeCaptions(transcript: Transcript, playing: Boolean, modifier: Modifier = Modifier) {
    val lines = transcript.spoken
    val position = rememberEpisodePosition(playing)
    val active = transcript.activeIndex(position)
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var heldUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragged) { if (dragged) heldUntil = System.currentTimeMillis() + 4_000L }
    val density = LocalDensity.current
    LaunchedEffect(active) {
        if (active < 0 || System.currentTimeMillis() < heldUntil || listState.isScrollInProgress) return@LaunchedEffect
        val target = (active - 1).coerceAtLeast(0)
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
        if (info != null) {
            listState.animateScrollBy(info.offset.toFloat() - with(density) { 8.dp.toPx() })
        } else {
            listState.scrollToItem(target)
        }
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 12.dp, bottom = 120.dp),
        modifier = modifier.verticalFadingEdges(topFraction = 0.06f, bottomFraction = 0.18f),
    ) {
        itemsIndexed(lines, key = { index, line -> "${line.startMs}:$index" }) { index, line ->
            val read = when {
                transcript.timing == TranscriptTiming.NONE -> line.text.length
                index < active -> line.text.length
                index == active -> transcript.spokenChars(index, position)
                else -> 0
            }
            val music = line.kind == TranscriptKind.MUSIC
            val text = buildAnnotatedString {
                val shown = if (music) "♪ " + line.text else line.text
                val lit = if (music) (if (read > 0) shown.length else 0) else read.coerceAtMost(shown.length)
                withStyle(SpanStyle(color = Color.White)) { append(shown.substring(0, lit)) }
                withStyle(SpanStyle(color = Unread)) { append(shown.substring(lit)) }
            }
            Text(
                text = text,
                fontSize = 25.sp,
                lineHeight = 33.sp,
                fontWeight = FontWeight.Bold,
                fontStyle = if (music) FontStyle.Italic else FontStyle.Normal,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                    ) {
                        SongPlayer.seekTo(com.music.spotui.podcast.InsertedAds.toFileMs(line.startMs))
                        heldUntil = 0L
                    }
                    .padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
    }
}

/** The chapter playing at [positionMs], or null before the first chapter or without chapters. */
fun chapterAt(chapters: List<Chapter>, positionMs: Long): Chapter? =
    chapters.lastOrNull { it.startMs <= positionMs }?.takeIf { positionMs < it.endMs || it == chapters.last() }

/**
 * Cuts small gaps into the seek bar's track where chapters meet, so it reads as one segment per
 * chapter. Applied to the track itself, so the thumb is drawn over it whole and the background
 * shows through each gap.
 */
fun Modifier.chapterGaps(chapters: List<Chapter>, durationMs: Long): Modifier =
    if (chapters.size < 2 || durationMs <= 0L) this else this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val gap = 2.5.dp.toPx()
            for (chapter in chapters.drop(1)) {
                val fraction = chapter.startMs.toFloat() / durationMs
                if (fraction <= 0f || fraction >= 1f) continue
                val x = size.width * fraction
                drawRect(Color.Black, topLeft = Offset(x - gap / 2f, 0f), size = Size(gap, size.height), blendMode = BlendMode.Clear)
            }
        }

/** The "Chapters" button above the seek bar of an episode, which opens the chapter list. */
@Composable
fun ChaptersPill(chapters: List<Chapter>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.14f))
            .clickable(role = Role.Button) { open = true }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ListGlyph(Modifier.size(14.dp), Color.White)
        Text(Lang.t("Chapters"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
    }
    if (open) ChaptersSheet(chapters, onDismiss = { open = false })
}

@Composable
private fun ListGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        for (i in 0..2) {
            val y = size.height * (0.22f + i * 0.28f)
            drawCircle(tint, stroke * 0.75f, Offset(size.width * 0.1f, y))
            drawLine(tint, Offset(size.width * 0.3f, y), Offset(size.width * 0.95f, y), stroke, StrokeCap.Round)
        }
    }
}

/** The list of chapters; a tap plays from the start of a chapter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChaptersSheet(chapters: List<Chapter>, onDismiss: () -> Unit) {
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetColor,
    ) {
        val position = rememberEpisodePosition(true, intervalMs = 1_000L)
        val current = chapterAt(chapters, position)
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(Lang.t("Chapters"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 20.dp))
            if (EpisodeNow.current?.chaptersFromDescription == true) {
                Text(Lang.t("Taken from the times in the episode description."), color = Subdued, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                itemsIndexed(chapters) { _, chapter ->
                    ChapterRow(chapter, chapter == current) {
                        SongPlayer.seekTo(com.music.spotui.podcast.InsertedAds.toFileMs(chapter.startMs))
                        if (!SongPlayer.isPlaying()) SongPlayer.play()
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterRow(chapter: Chapter, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                chapter.title,
                color = if (current) com.music.spotui.ui.theme.AppPalette else Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                clock(chapter.startMs) + (if (chapter.endMs > chapter.startMs) " · " + minutes(chapter.endMs - chapter.startMs) else ""),
                color = Subdued,
                fontSize = 12.sp,
            )
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%d:%02d", m, sec)
}

private fun minutes(ms: Long): String {
    val min = (ms / 60_000L).coerceAtLeast(1L)
    return if (min >= 60) "${min / 60} hr ${min % 60} min" else "$min min"
}

// ---------------------------------------------------------------------------------------------
// Transport buttons for episodes
// ---------------------------------------------------------------------------------------------

/** The podcast speeds the speed button steps through. */
private val SPEEDS = floatArrayOf(1f, 1.2f, 1.5f, 1.75f, 2f, 0.8f)

private fun speedText(speed: Float): String {
    val rounded = (speed * 100).toInt() / 100f
    val text = if (abs(rounded - rounded.toInt()) < 0.001f) rounded.toInt().toString() else rounded.toString().trimEnd('0')
    return text + "x"
}

/** Shows the podcast speed; a tap moves to the next speed and a long press returns to 1x. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EpisodeSpeedButton() {
    val context = LocalContext.current
    var speed by remember { mutableFloatStateOf(SoundFx.podcastSpeed(context)[0]) }
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onLongClick = {
                    SoundFx.setPodcastSpeed(context, 1f)
                    speed = 1f
                },
            ) {
                val index = SPEEDS.indexOfFirst { abs(it - speed) < 0.01f }
                val next = SPEEDS[(index + 1).mod(SPEEDS.size)]
                SoundFx.setPodcastSpeed(context, next)
                speed = next
            }
            .semantics { contentDescription = Lang.t("Playback speed") + " " + speedText(speed) },
        contentAlignment = Alignment.Center,
    ) {
        Text(speedText(speed), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** Moves back or forward within the episode by the length chosen in Settings. */
@Composable
fun EpisodeSkipButton(forward: Boolean) {
    val context = LocalContext.current
    val seconds = ((if (forward) PodcastExtras.skipForwardMs(context) else PodcastExtras.skipBackMs(context)) / 1000).toInt()
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { PodcastExtras.skip(context, forward) }
            .semantics { contentDescription = Lang.t(if (forward) "Forward {} seconds" else "Back {} seconds").replace("{}", seconds.toString()) },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(36.dp)) {
            val stroke = Stroke(width = size.minDimension * 0.075f, cap = StrokeCap.Round)
            val inset = size.minDimension * 0.12f
            val rect = Rect(inset, inset, size.width - inset, size.height - inset)
            // An open circle with an arrow head at its top, turning the way of the skip.
            val start = if (forward) -60f else -120f
            val sweep = if (forward) -300f else 300f
            drawArc(Color.White, start, sweep, false, topLeft = rect.topLeft, size = rect.size, style = stroke)
            val tipX = if (forward) size.width * 0.62f else size.width * 0.38f
            val dir = if (forward) 1f else -1f
            val head = Path().apply {
                moveTo(tipX + dir * size.width * 0.12f, inset)
                lineTo(tipX - dir * size.width * 0.04f, inset - size.height * 0.1f)
                lineTo(tipX - dir * size.width * 0.04f, inset + size.height * 0.1f)
                close()
            }
            drawPath(head, Color.White)
        }
        Text(seconds.toString(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** Opens the sleep timer; the moon is lit while a timer runs. */
@Composable
fun EpisodeSleepButton() {
    var open by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(SleepTimer.mode() != SleepTimer.OFF) }
    LaunchedEffect(open) {
        on = SleepTimer.mode() != SleepTimer.OFF
        while (on) {
            com.music.spotui.ui.components.visibleDelay(1_000L)
            on = SleepTimer.mode() != SleepTimer.OFF
        }
    }
    val tint = if (on) com.music.spotui.ui.theme.AppPalette else Color.White
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { open = true }
            .semantics { contentDescription = Lang.t("Sleep timer") },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(24.dp)) {
            // A crescent moon: a full circle with a second circle cut out of it.
            val r = size.minDimension * 0.42f
            val c = Offset(size.width * 0.48f, size.height * 0.52f)
            val moon = Path().apply { addOval(Rect(c, r)) }
            val bite = Path().apply { addOval(Rect(Offset(c.x + r * 0.55f, c.y - r * 0.45f), r * 0.85f)) }
            val shape = Path().apply { op(moon, bite, androidx.compose.ui.graphics.PathOperation.Difference) }
            drawPath(shape, tint, style = Stroke(width = size.minDimension * 0.09f))
        }
    }
    if (open) com.music.spotui.ui.screens.SleepTimerSheet(onDismiss = { open = false })
}

// ---------------------------------------------------------------------------------------------
// Cards under the player
// ---------------------------------------------------------------------------------------------

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CardColor)
            .padding(16.dp),
    ) { content() }
}

@Composable
private fun CardTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(
                action,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/** Time since [iso] in the short form the comments use: "now", "5m", "3h", "2d", "2w", "4mo", "1y". */
fun timeAgo(iso: String, now: Long = System.currentTimeMillis()): String {
    val at = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull() ?: return ""
    val minutes = ((now - at) / 60_000L).coerceAtLeast(0L)
    return when {
        minutes < 1 -> Lang.t("now")
        minutes < 60 -> "${minutes}m"
        minutes < 60 * 24 -> "${minutes / 60}h"
        minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)}d"
        minutes < 60 * 24 * 30 -> "${minutes / (60 * 24 * 7)}w"
        minutes < 60 * 24 * 365 -> "${minutes / (60 * 24 * 30)}mo"
        else -> "${minutes / (60 * 24 * 365)}y"
    }
}

/**
 * The cards Now Playing lists under the player for an episode, in the official app's order:
 * comments, chapters, about the podcast and about the episode.
 */
@Composable
fun EpisodeCards(extras: EpisodeNow.Extras, navController: NavController) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 24.dp)) {
        val page = extras.comments
        if (PodcastExtras.showComments(context) && page != null && page.access != CommentAccess.HIDDEN) {
            CommentsCard(page)
        }
        if (extras.chapters.isNotEmpty()) ChaptersCard(extras)
        extras.show?.let { AboutPodcastCard(it, navController) }
        if (extras.description.isNotBlank() || extras.title.isNotBlank()) AboutEpisodeCard(extras)
    }
}

@Composable
private fun Avatar(author: CommentAuthor, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).clip(if (author.isShow) RoundedCornerShape(6.dp) else CircleShape).background(Color(0xFF3A3A3A)),
        contentAlignment = Alignment.Center,
    ) {
        if (author.image.isNotBlank()) {
            ResilientArtworkImage(url = author.image, modifier = Modifier.fillMaxSize(), compact = true)
        } else {
            Text(author.name.take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun HeartGlyph(filled: Boolean, tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val heart = Path().apply {
            moveTo(w / 2f, h * 0.88f)
            cubicTo(w * -0.1f, h * 0.45f, w * 0.18f, h * -0.05f, w / 2f, h * 0.26f)
            cubicTo(w * 0.82f, h * -0.05f, w * 1.1f, h * 0.45f, w / 2f, h * 0.88f)
            close()
        }
        if (filled) drawPath(heart, tint) else drawPath(heart, tint, style = Stroke(width = w * 0.1f))
    }
}

@Composable
private fun CommentItem(comment: EpisodeComment, compact: Boolean, onReply: (EpisodeComment) -> Unit) {
    var showReplies by remember(comment.uri) { mutableStateOf(false) }
    var revealed by remember(comment.uri) { mutableStateOf(!comment.sensitive) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Avatar(comment.author, 32.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    comment.author.name.ifBlank { Lang.t("Listener") },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(" · " + timeAgo(comment.createdIso), color = Subdued, fontSize = 12.sp, maxLines = 1)
                if (comment.pinned) Text(" · " + Lang.t("Pinned"), color = Subdued, fontSize = 12.sp, maxLines = 1)
            }
            if (revealed) {
                Text(
                    comment.text,
                    color = Color.White,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    maxLines = if (compact) 4 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            } else {
                Text(
                    Lang.t("This comment may be sensitive. Tap to show it."),
                    color = Subdued,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp).clickable { revealed = true },
                )
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button) { EpisodeNow.toggleHeart(comment) }.padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeartGlyph(comment.myReaction != null, if (comment.myReaction != null) Color(0xFFE5484D) else Subdued, Modifier.size(15.dp))
                    if (comment.reactions > 0) Text(comment.reactions.toString(), color = Subdued, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
                }
                Text(
                    Lang.t("Reply"),
                    color = Subdued,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 10.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button) { onReply(comment) }.padding(4.dp),
                )
            }
            if (comment.replyCount > 0) {
                Row(
                    Modifier.padding(top = 4.dp).clickable {
                        showReplies = !showReplies
                        if (showReplies && comment.replies.size < comment.replyCount) EpisodeNow.loadReplies(comment)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(24.dp).height(1.dp).background(Subdued))
                    Text(
                        if (showReplies) Lang.t("Hide replies")
                        else if (comment.replyCount == 1) Lang.t("View 1 reply")
                        else Lang.t("View {} replies").replace("{}", comment.replyCount.toString()),
                        color = Subdued,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                    )
                }
                if (showReplies) {
                    Column(Modifier.animateContentSize()) {
                        comment.replies.forEach { reply ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Avatar(reply.author, 24.dp)
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Row {
                                        Text(reply.author.name.ifBlank { Lang.t("Listener") }, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                        Text(" · " + timeAgo(reply.createdIso), color = Subdued, fontSize = 11.sp)
                                    }
                                    Text(reply.text, color = Color.White, fontSize = 13.sp, lineHeight = 18.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentsCard(page: CommentPage) {
    var sheet by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<EpisodeComment?>(null) }
    Card {
        CardTitle(
            Lang.t("Comments"),
            if (page.total > 0) Lang.t("Show all ({})").replace("{}", page.total.toString()) else null,
        ) { sheet = true }
        if (page.comments.isEmpty()) {
            Text(Lang.t("No comments yet. Be the first to share what you think."), color = Subdued, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        page.comments.take(3).forEach { comment ->
            CommentItem(comment, compact = true) {
                replyTo = it
                sheet = true
            }
        }
        CommentPrompt(page.access) { sheet = true }
    }
    if (sheet) {
        CommentsSheet(replyTo) {
            sheet = false
            replyTo = null
        }
    }
}

/** The reason commenting is not open, or null when the account may comment. */
private fun restriction(access: CommentAccess): String? = when (access) {
    CommentAccess.OPEN, CommentAccess.HIDDEN -> null
    CommentAccess.DISABLED -> Lang.t("Comments are turned off for this episode.")
    CommentAccess.NEW_ACCOUNT -> Lang.t("New accounts can't comment yet.")
    CommentAccess.ALREADY_COMMENTED -> Lang.t("You've already commented on this episode.")
    CommentAccess.RESTRICTED -> Lang.t("Commenting isn't available for your account.")
}

@Composable
private fun CommentPrompt(access: CommentAccess, onClick: () -> Unit) {
    val reason = restriction(access)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(50))
            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
            .clickable(enabled = reason == null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Text(reason ?: Lang.t("Leave a comment…"), color = Subdued, fontSize = 13.sp)
    }
}

/**
 * Every comment on the episode, with more loaded as the list nears its end, and a field to
 * write a comment or a reply. Nothing is published until the listener taps Post.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommentsSheet(startReply: EpisodeComment?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val extras = EpisodeNow.current
    val page = extras?.comments
    var replyTo by remember { mutableStateOf(startReply) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetColor,
    ) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Text(
                Lang.t("Comments") + (page?.total?.takeIf { it > 0 }?.let { " ($it)" } ?: ""),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            val list = page?.comments.orEmpty()
            val state = rememberLazyListState()
            LaunchedEffect(state.layoutInfo.visibleItemsInfo.lastOrNull()?.index, list.size) {
                val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
                if (last >= list.size - 3) EpisodeNow.moreComments()
            }
            LazyColumn(state = state, modifier = Modifier.heightIn(max = 480.dp).padding(horizontal = 20.dp)) {
                itemsIndexed(list, key = { _, c -> c.uri }) { _, comment ->
                    CommentItem(comment, compact = false) { replyTo = it }
                }
            }
            val reason = page?.let { restriction(it.access) }
            if (reason != null && replyTo == null) {
                Text(reason, color = Subdued, fontSize = 13.sp, modifier = Modifier.padding(20.dp))
            } else {
                replyTo?.let { target ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Lang.t("Replying to {}").replace("{}", target.author.name.ifBlank { Lang.t("Listener") }),
                            color = Subdued,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(Lang.t("Cancel"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { replyTo = null }.padding(4.dp))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        if (draft.isEmpty()) Text(Lang.t(if (replyTo != null) "Write a reply…" else "Leave a comment…"), color = Subdued, fontSize = 14.sp)
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it.take(500) },
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(Color.White),
                            maxLines = 5,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val canSend = draft.isNotBlank() && !sending
                    Text(
                        Lang.t("Post"),
                        color = if (canSend) com.music.spotui.ui.theme.AppPalette else Subdued,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable(enabled = canSend, role = Role.Button) {
                                sending = true
                                EpisodeNow.send(context, draft, replyTo) { ok ->
                                    sending = false
                                    if (ok) {
                                        draft = ""
                                        replyTo = null
                                    }
                                }
                            }
                            .padding(8.dp),
                    )
                }
                Text(
                    Lang.t("Comments are posted publicly with your Spotify profile name."),
                    color = Subdued,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun ChaptersCard(extras: EpisodeNow.Extras) {
    var sheet by remember { mutableStateOf(false) }
    val position = rememberEpisodePosition(SongPlayer.isPlaying(), intervalMs = 1_000L)
    val current = chapterAt(extras.chapters, position)
    val start = (extras.chapters.indexOf(current) - 1).coerceAtLeast(0).coerceAtMost((extras.chapters.size - 4).coerceAtLeast(0))
    Card {
        CardTitle(
            Lang.t("Chapters"),
            if (extras.chapters.size > 4) Lang.t("Show all ({})").replace("{}", extras.chapters.size.toString()) else null,
        ) { sheet = true }
        Text(
            Lang.t(if (extras.chaptersFromDescription) "Taken from the times in the episode description." else "These chapters are auto-generated."),
            color = Subdued,
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        extras.chapters.drop(start).take(4).forEach { chapter ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) {
                        SongPlayer.seekTo(com.music.spotui.podcast.InsertedAds.toFileMs(chapter.startMs))
                        if (!SongPlayer.isPlaying()) SongPlayer.play()
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        chapter.title,
                        color = if (chapter == current) com.music.spotui.ui.theme.AppPalette else Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(clock(chapter.startMs), color = Subdued, fontSize = 12.sp)
                }
            }
        }
    }
    if (sheet) ChaptersSheet(extras.chapters) { sheet = false }
}

@Composable
private fun ExpandableText(text: String, collapsedLines: Int) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Column(Modifier.animateContentSize()) {
        Text(
            text,
            color = Subdued,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow },
        )
        if (overflow || expanded) {
            Text(
                Lang.t(if (expanded) "Show less" else "See more"),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp).clickable { expanded = !expanded },
            )
        }
    }
}

@Composable
private fun AboutPodcastCard(show: com.music.spotui.podcast.ShowInfo, navController: NavController) {
    val context = LocalContext.current
    Card {
        CardTitle(Lang.t("About the podcast"))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF333333))
                    .clickable { navController.navigate(showRoute(show.id, show.name)) },
            ) {
                if (show.cover.isNotBlank()) ResilientArtworkImage(url = show.cover, modifier = Modifier.fillMaxSize(), compact = true)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp).clickable { navController.navigate(showRoute(show.id, show.name)) }) {
                Text(show.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank()) Text(show.publisher, color = Subdued, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                Modifier
                    .padding(start = 8.dp)
                    .clip(RoundedCornerShape(50))
                    .border(1.dp, if (show.followed) Color.Transparent else Color.White.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .background(if (show.followed) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable(role = Role.Button) { EpisodeNow.follow(context, !show.followed) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(Lang.t(if (show.followed) "Following" else "Follow"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (show.description.isNotBlank()) ExpandableText(show.description, 3)
    }
}

private fun releaseText(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val date = Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate()
        val pattern = if (date.year == java.time.LocalDate.now().year) "MMM d" else "MMM d, yyyy"
        date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }.getOrDefault("")
}

@Composable
private fun AboutEpisodeCard(extras: EpisodeNow.Extras) {
    Card {
        CardTitle(Lang.t("About the episode"))
        if (extras.title.isNotBlank()) Text(extras.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        val meta = listOf(releaseText(extras.releaseIso), extras.durationMs.takeIf { it > 0 }?.let { minutes(it) }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (meta.isNotBlank()) Text(meta, color = Subdued, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
        if (extras.description.isNotBlank()) ExpandableText(extras.description, 5)
    }
}

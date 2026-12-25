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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.outline
import com.music.spotui.ui.components.DrawInvalidationSignal
import com.music.spotui.ui.components.PlaybackTransportGlyph
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.alongText
import com.music.spotui.ui.components.drawBehindOptionalSignal
import com.music.spotui.ui.components.rememberSyncedProgressClock
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** A row title on Home with an optional action on the right ("See all"). */
@Composable
internal fun HomeBlockTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 18.dp, bottom = 8.dp),
    ) {
        Text(
            Lang.t(title),
            color = ZiroTextPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (action != null && onAction != null) {
            Text(
                Lang.t(action),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// New releases
// ---------------------------------------------------------------------------------------------

/** A horizontal row of the newest releases from followed artists, with See all. */
@Composable
internal fun NewReleasesRow(navController: NavController, albums: List<AlbumsModel>) {
    if (albums.isEmpty()) return
    HomeBlockTitle("New releases", "See all") {
        navController.navigate(com.music.spotui.releases.NEW_RELEASES_ROUTE) { launchSingleTop = true }
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        flingBehavior = com.music.spotui.vibes.rememberStageFling(),
    ) {
        items(albums.take(12), key = { "nr:" + it.id }) { album ->
            ReleaseTile(album, width = homeCard().width - 14.dp) {
                navController.navigate(albumRoute(album.name, album.artists, album.time, album.spotifyId))
            }
        }
    }
}

/** One release: cover, name, and kind · artist · when. */
@Composable
internal fun ReleaseTile(album: AlbumsModel, width: Dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(
        modifier = Modifier
            .width(width)
            .graphicsLayer { val k = if (pressed) 0.96f else 1f; scaleX = k; scaleY = k }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
    ) {
        GlideImage(
            model = album.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(PageStyles.current.homeCovers.outline(8f)).background(GridBackground),
        )
        Text(
            Lang.name(album.name),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            listOfNotNull(releaseKind(album.type), Lang.name(album.artists).takeIf { it.isNotBlank() }, releaseWhen(album.time))
                .joinToString(" · "),
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 15.sp,
        )
    }
}

/** "Single", "Album" or "EP"-style label for a Spotify album type, or null. */
internal fun releaseKind(type: String): String? = when (type.lowercase()) {
    "single" -> Lang.t("Single")
    "album" -> Lang.t("Album")
    "compilation" -> Lang.t("Compilation")
    "ep" -> "EP"
    else -> null
}

/** Days since [isoDate] (the date part of an ISO date or time), or null when it does not parse. */
internal fun releaseAge(isoDate: String, today: LocalDate = LocalDate.now()): Long? = runCatching {
    ChronoUnit.DAYS.between(LocalDate.parse(isoDate.take(10)), today)
}.getOrNull()

/** "Today", "Yesterday", "3 days ago", or the date for older releases. */
internal fun releaseWhen(isoDate: String, today: LocalDate = LocalDate.now()): String? {
    val days = releaseAge(isoDate, today) ?: return null
    return when {
        days < 0 -> null
        days == 0L -> Lang.t("Today")
        days == 1L -> Lang.t("Yesterday")
        days < 7 -> Lang.format("{} days ago", days)
        else -> runCatching {
            DateText.of(LocalDate.parse(isoDate.take(10)), "MMMd")
        }.getOrNull()
    }
}

// ---------------------------------------------------------------------------------------------
// Now playing
// ---------------------------------------------------------------------------------------------

/**
 * The Now playing block in the Home feed: cover, title, artist, a thin progress line and the
 * previous, play and next buttons. A tap elsewhere opens the full player. Nothing is drawn while
 * no song is selected.
 */
@Composable
internal fun NowPlayingCard(navController: NavController) {
    val player: PlayerViewModel = hiltViewModel()
    val title = player.currentSongTitle.value
    if (title.isBlank()) return
    val context = LocalContext.current
    val playing = player.currentSongPlayingState.value
    val songId = player.currentSongId.value
    val clock = rememberSyncedProgressClock(playing = playing, songId = songId)
    Column(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(GridBackground.copy(alpha = 0.92f))
            .clickable(role = Role.Button) { NowPlayingPane.show(navController) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(10.dp)) {
            ResilientArtworkImage(
                url = player.currentSongCoverUri.value,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
                compact = true,
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(Lang.t("Now playing"), color = AppPalette, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Lang.name(player.currentSongSinger.value), color = ZiroTextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Transport(
                playing = playing,
                size = 40.dp,
                onPrevious = { player.playPreviousSong(player.queue.value, context) },
                onToggle = { if (playing) SongPlayer.pause() else SongPlayer.play() },
                onNext = { player.playNextSongs(player.queue.value, context) },
            )
        }
        PlayedProgressLine(
            fractionProvider = { clock.fractionAt() },
            drawSignal = clock.signal,
            onWidthPx = clock::recordWidthPx,
        )
    }
}

/** Draw-phase-only hairline progress bar for [NowPlayingCard]. */
@Composable
internal fun PlayedProgressLine(
    fractionProvider: () -> Float,
    modifier: Modifier = Modifier,
    drawSignal: DrawInvalidationSignal? = null,
    onWidthPx: ((Float) -> Unit)? = null,
) {
    val trackColor = ZiroTextSecondary.copy(alpha = 0.25f)
    val fillColor = ZiroTextPrimary
    Spacer(
        modifier
            .fillMaxWidth()
            .height(2.dp)
            .redrawnAlone()
            .drawBehindOptionalSignal(drawSignal) {
                onWidthPx?.invoke(size.width)
                drawRect(trackColor)
                drawRect(fillColor, size = Size(size.width * fractionProvider().coerceIn(0f, 1f), size.height))
            },
    )
}

/** Previous, play or pause, and next, as round buttons. */
@Composable
private fun Transport(
    playing: Boolean,
    size: Dp,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    big: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (big) 22.dp else 2.dp)) {
        RoundButton(Lang.t("Previous"), size * 0.8f, onPrevious) { drawSkip(ZiroTextPrimary, forward = false) }
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .graphicsLayer { val k = if (pressed) 0.9f else 1f; scaleX = k; scaleY = k }
                .clip(CircleShape)
                .background(if (big) Color.White else ZiroTextPrimary)
                .semantics { contentDescription = Lang.t(if (playing) "Pause" else "Play") }
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onToggle),
        ) {
            PlaybackTransportGlyph(loading = false, playing = playing, tint = if (big) Color.Black else AppBackground, size = size * 0.42f, stroke = 2.dp)
        }
        RoundButton(Lang.t("Next"), size * 0.8f, onNext) { drawSkip(ZiroTextPrimary, forward = true) }
    }
}

@Composable
private fun RoundButton(label: String, size: Dp, onClick: () -> Unit, glyph: DrawScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .graphicsLayer { val k = if (pressed) 0.85f else 1f; scaleX = k; scaleY = k }
            .clip(CircleShape)
            .semantics { contentDescription = label }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Canvas(Modifier.size(size * 0.46f), onDraw = glyph)
    }
}

/**
 * The player of the Minimal Home: as large a cover as the space allows, the title and artist,
 * a seek bar that can be dragged, and big previous, play and next buttons. Changing the song
 * takes one tap. While nothing is selected it says how to start.
 */
@Composable
internal fun MinimalPlayer(navController: NavController, modifier: Modifier = Modifier) {
    val player: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val title = player.currentSongTitle.value
    val playing = player.currentSongPlayingState.value
    val songId = player.currentSongId.value
    val clock = rememberSyncedProgressClock(playing = playing, songId = songId)
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (title.isBlank()) {
            Text(
                Lang.t("Pick a playlist above to start."),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.Center),
            )
            return@BoxWithConstraints
        }
        // The cover takes what is left after the text, the seek bar and the buttons (about 190 dp).
        val coverSide = (maxHeight - 190.dp).coerceIn(0.dp, maxWidth)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (coverSide >= 96.dp) {
                ResilientArtworkImage(
                    url = player.currentSongCoverUri.value,
                    highRes = coverSide > 220.dp,
                    modifier = Modifier
                        .size(coverSide)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { NowPlayingPane.show(navController) },
                )
                Spacer(Modifier.height(16.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f).clickable { NowPlayingPane.show(navController) }) {
                    Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Lang.name(player.currentSongSinger.value), color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(12.dp))
            SeekLine(
                fractionProvider = { clock.fractionAt() },
                drawSignal = clock.signal,
                onWidthPx = clock::recordWidthPx,
            ) { picked ->
                val targetMs = clock.commitSeek(picked)
                SongPlayer.seekTo(targetMs)
            }
            Spacer(Modifier.height(14.dp))
            Transport(
                playing = playing,
                size = 64.dp,
                big = true,
                onPrevious = { player.playPreviousSong(player.queue.value, context) },
                onToggle = { if (playing) SongPlayer.pause() else SongPlayer.play() },
                onNext = { player.playNextSongs(player.queue.value, context) },
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

/** A seek bar: tap or drag to pick a point; [onSeek] gets the fraction when the finger lifts. */
@Composable
internal fun SeekLine(
    fractionProvider: () -> Float,
    drawSignal: DrawInvalidationSignal? = null,
    onWidthPx: ((Float) -> Unit)? = null,
    onSeek: (Float) -> Unit,
) {
    val draggingState = remember { mutableStateOf<Float?>(null) }
    val trackColor = ZiroTextSecondary.copy(alpha = 0.3f)
    val fillColor = ZiroTextPrimary
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .redrawnAlone(room = 8.dp)
            .semantics { contentDescription = Lang.t("Seek") }
            .pointerInput(Unit) {
                detectTapGestures { offset -> onSeek((offset.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> draggingState.value = (offset.x / size.width).coerceIn(0f, 1f) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        draggingState.value = (change.position.x / size.width).coerceIn(0f, 1f)
                    },
                    onDragEnd = { draggingState.value?.let(onSeek); draggingState.value = null },
                    onDragCancel = { draggingState.value = null },
                )
            }
            .drawBehindOptionalSignal(drawSignal) {
                onWidthPx?.invoke(size.width)
                val drag = draggingState.value
                val shown = (drag ?: fractionProvider()).coerceIn(0f, 1f)
                val y = size.height / 2
                val h = if (drag != null) 6.dp.toPx() else 4.dp.toPx()
                drawRoundRect(trackColor, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(fillColor, Offset(0f, y - h / 2), Size(size.width * shown, h), CornerRadius(h / 2))
                drawCircle(fillColor, radius = if (drag != null) 8.dp.toPx() else 6.dp.toPx(), center = Offset(size.width * shown, y))
            },
    )
}

/** The link at the end of the Home feed that opens the Home layout editor. */
@Composable
internal fun CustomizeHomeLink(onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
        Text(
            Lang.t("Customize Home"),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(GridBackground)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Glyphs
// ---------------------------------------------------------------------------------------------

internal fun DrawScope.drawChevron(color: Color, right: Boolean = true) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        if (right) { moveTo(w * 0.3f, h * 0.12f); lineTo(w * 0.72f, h * 0.5f); lineTo(w * 0.3f, h * 0.88f) }
        else { moveTo(w * 0.7f, h * 0.12f); lineTo(w * 0.28f, h * 0.5f); lineTo(w * 0.7f, h * 0.88f) }
    }
    alongText { drawPath(path, color, style = Stroke(width = w * 0.16f, cap = StrokeCap.Round)) }
}

private fun DrawScope.drawSkip(color: Color, forward: Boolean) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        if (forward) { moveTo(w * 0.1f, h * 0.1f); lineTo(w * 0.72f, h * 0.5f); lineTo(w * 0.1f, h * 0.9f); close() }
        else { moveTo(w * 0.9f, h * 0.1f); lineTo(w * 0.28f, h * 0.5f); lineTo(w * 0.9f, h * 0.9f); close() }
    }
    drawPath(path, color)
    val x = if (forward) w * 0.82f else w * 0.18f
    drawLine(color, Offset(x, h * 0.12f), Offset(x, h * 0.88f), strokeWidth = w * 0.13f, cap = StrokeCap.Round)
}

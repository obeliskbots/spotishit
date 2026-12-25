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

import android.content.Context
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.quality.PlayingQuality
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.scrollingText
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.TitleSize
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.likeBurst
import com.music.spotui.vibes.rememberLikeBurst
import kotlinx.coroutines.delay

/** How long a new song may take to name its source before the line that is kept free for it closes. */
private const val SOURCE_WAIT_MS = 10_000L

/** The height that one line of the badge's text takes with its distance to the artist. */
private val FIRST_LINE = 15.sp
private val LINE_GAP = 4.dp

/** The height of the last quality line in pixels; negative until the first one was shown. */
private var lastLinePx = -1

/**
 * The line under the artist with the quality and the source. While a song loads, its source is not
 * known yet; the line keeps its place then, so the title and the small cover beside it do not move
 * and change their size with every song.
 */
@Composable
private fun QualityLine(songId: Int, source: String, quality: String, shown: Boolean) {
    if (!shown) return
    if (source.isNotBlank()) {
        PlayingQuality(songId, source, quality, Modifier.onSizeChanged { lastLinePx = it.height }.padding(top = LINE_GAP))
        return
    }
    var waiting by remember(songId) { mutableStateOf(true) }
    LaunchedEffect(songId) {
        delay(SOURCE_WAIT_MS)
        // What plays has no source to name, and what follows is most likely of the same kind.
        lastLinePx = 0
        waiting = false
    }
    if (!waiting) return
    val height = with(LocalDensity.current) { if (lastLinePx < 0) FIRST_LINE.toDp() + LINE_GAP else lastLinePx.toDp() }
    Spacer(Modifier.height(height))
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlayerInfo(
    songTitle: String,
    songSinger: String,
    songId: Int,
    context: Context,
    isLiked: MutableState<Boolean>,
    source: String = "",
    /** Whether the line with the source and the quality is switched on; [source] is empty while it is not known. */
    sourceShown: Boolean = true,
    /** The quality text the source gave; used for the badge only until the player's format is known. */
    quality: String = "",
    onArtistClick: (() -> Unit)? = null,
    onTitleClick: (() -> Unit)? = null,
    spotifyTrackId: String = "",
    /** The song as the queue holds it, for the save button. */
    saveSong: com.music.spotui.data.entity.SongsModel? = null,
    savable: Boolean = true,
    playing: Boolean = false,
    coverUrl: String = "",
    showCoverThumb: Boolean = false,
) {

    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(25.dp, 10.dp)
    ) {

        // The text block's measured height. The small cover takes exactly this height, so its top
        // lines up with the title and its bottom with the last line, as in the official layout.
        var textBlockPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        val thumbSize = if (textBlockPx > 0) {
            with(androidx.compose.ui.platform.LocalDensity.current) { textBlockPx.toDp() }.coerceIn(44.dp, 64.dp)
        } else {
            48.dp
        }
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            // The small cover shown while a Canvas plays, at the start of the title row.
            // It is decoded at its shown size and is not composed while the artwork is on screen.
            androidx.compose.animation.AnimatedVisibility(
                visible = showCoverThumb && coverUrl.isNotBlank(),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                    androidx.compose.animation.expandHorizontally(androidx.compose.animation.core.tween(220)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) +
                    androidx.compose.animation.shrinkHorizontally(androidx.compose.animation.core.tween(200)),
            ) {
                com.music.spotui.ui.components.ResilientArtworkImage(
                    url = coverUrl,
                    modifier = Modifier
                        .padding(end = 14.dp)
                        .size(thumbSize)
                        .clip(RoundedCornerShape(4.dp)),
                    highRes = false,
                    compact = true,
                    contentDescription = "",
                )
            }
            val pageStyle = PageStyles.current
            // Beside the small cover of a Canvas the title keeps its place at the start.
            val centred = pageStyle.titleCentred && !showCoverThumb
            Column(
                Modifier
                    .onSizeChanged { textBlockPx = it.height }
                    .customizePart(Part.TITLE)
                    // The save button takes room on one side only; the same room on the other centres the title on the screen.
                    .then(if (centred) Modifier.fillMaxWidth().padding(start = if (savable) 52.dp else 12.dp) else Modifier),
                horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                Text(
                    modifier = Modifier
                        .then(
                            if (onTitleClick != null) Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onTitleClick() } else Modifier,
                        )
                        .redrawnAlone(room = 8.dp)
                        .scrollingText(Lang.name(songTitle), rounds = if (playing) Int.MAX_VALUE else 0),
                    text = Lang.name(songTitle),
                    color = Color.White,
                    fontSize = 19.sp * pageStyle.titleSize.scale,
                    // Headings of the listener's own font are drawn in it; the standard title stays as it is.
                    fontFamily = if (AppFonts.choice.titles.isNotEmpty()) AppTitle else null,
                    fontWeight = if (pageStyle.titleSize == TitleSize.NORMAL) FontWeight.Medium else FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = Lang.name(songSinger),
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = if (onArtistClick != null) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onArtistClick() } else Modifier,
                )
                QualityLine(songId, source, quality, shown = sourceShown)
            }
        }

        val likeBurst = rememberLikeBurst(isLiked.value, songId)
        val likeDemo = CustomizeMode.likeDemo
        val firstLikeDemo = remember { likeDemo }
        LaunchedEffect(likeDemo) { if (likeDemo != firstLikeDemo) likeBurst.fire() }
        val saveView = androidx.compose.ui.platform.LocalView.current
        if (savable) com.music.spotui.ui.components.SaveButton(
            saved = isLiked.value,
            item = songId,
            size = 26.dp,
            touch = 40.dp,
            on = accentOnDark(AppPalette),
            modifier = Modifier.customizePart(Part.LIKE).likeBurst(likeBurst, accentOnDark(AppPalette), ZiroRed),
        ) {
            val song = saveSong
                ?: com.music.spotui.data.entity.SongsModel(songId, songTitle, "", songSinger, coverUrl, "", spotifyTrackId)
            com.music.spotui.ui.components.SaveSheet.tap(context, saveView, song)
        }
    }

}

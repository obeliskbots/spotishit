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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.additions.EngineMark
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.SourceLineMarks
import com.music.spotui.playlistedit.AddedBy
import com.music.spotui.playlistedit.AddedByLine
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.PreloadListArtwork
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SavedInTrackControl
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.components.TrackDownloadMark
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.rowIcon
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** Size of the cover in [TrackListRow]; [PreloadTrackRowArtwork] reads covers at this size. */
internal val TrackRowCoverSize = 52.dp

/**
 * Reads the covers of the [TrackListRow]s just past the edge of [listState]'s viewport into memory,
 * so covers already on disk are drawn as soon as their rows appear. [headerRows] is the number of
 * list items before the first song.
 */
@Composable
internal fun PreloadTrackRowArtwork(listState: LazyListState, songs: List<SongsModel>, headerRows: Int) {
    PreloadListArtwork(listState, TrackRowCoverSize) { index ->
        songs.getOrNull(index - headerRows)?.coverUri
    }
}

/**
 * The track row shared by the Liked Songs and Playlist pages. It shows the cover, the
 * playing-aware title and the artist line, and the dots menu. Tapping the row calls [onPlay], long-press and the dots call [onMenu], and the
 * swipe to the right calls [onQueue]. [showSavedIn] adds the heart control the
 * Playlist page shows before the dots; the Liked Songs page does not show it.
 *
 * [detail], when given, is a third line under the artists, such as a download's source and quality.
 * [addedHere] marks a song the listener added on this phone to a playlist of somebody else with the
 * small mark of the engine that plays it.
 * Rows of songs kept on the phone pass false for [prefetch], so they are not offered to the
 * visible-row prefetch, which prepares streams for songs that play from the network.
 *
 * In a page's Select mode [selected] is not null: a check box slides in before the cover as
 * [selectReveal] goes from 0 to 1 (read while laying out, so the slide recomposes nothing), and a
 * tap or a long press on the row calls [onSelect] instead of playing it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TrackListRow(
    index: Int,
    song: SongsModel,
    isCurrent: Boolean,
    playing: Boolean,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onMenu: () -> Unit,
    showSavedIn: Boolean = false,
    isDownloaded: Boolean,
    offlineUnavailable: Boolean = false,
    addedBy: AddedBy? = null,
    selected: Boolean? = null,
    selectReveal: () -> Float = { 1f },
    onSelect: () -> Unit = {},
    detail: AnnotatedString? = null,
    prefetch: Boolean = true,
    showCover: Boolean = true,
    addedHere: Boolean = false,
) {
    if (prefetch) {
        DisposableEffect(song) {
            NativePrefetch.row(song)
            onDispose { }
        }
    }

    SongSwipeRow(onQueue) {
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                // The whole height of a row takes a tap, so that none falls between two songs.
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onLongClick = if (selected != null) onSelect else onMenu,
                    onClick = if (selected != null) onSelect else onPlay,
                )
                // Rows start 16 dp from the edge, in line with the page header above them.
                .padding(start = 16.dp, end = 20.dp, top = 7.dp, bottom = 7.dp),
        ) {
            if (selected != null) {
                // The box and the gap after it are 28 dp wide when fully shown; the slot grows from
                // nothing, so the cover and titles slide right as the box fades in.
                Box(
                    Modifier.layout { measurable, _ ->
                        val reveal = selectReveal().coerceIn(0f, 1f)
                        // A 16 dp box and a 16 dp gap: the cover moves from 16 dp to 48 dp.
                        val full = 32.dp.roundToPx()
                        val placeable = measurable.measure(Constraints.fixed(full, 16.dp.roundToPx()))
                        layout((full * reveal).toInt(), placeable.height) {
                            placeable.placeWithLayer(0, 0) { alpha = reveal }
                        }
                    },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    SelectionBox(checked = selected)
                }
            }
            // The songs of an album share its cover, so its page leaves the covers out.
            if (showCover) ResilientArtworkImage(
                url = song.coverUri,
                compact = true,
                modifier = Modifier
                    .size(TrackRowCoverSize)
                    .clip(LookUi.round(5f))
                    .offlineUnavailableContent(offlineUnavailable),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (showCover) 13.dp else 0.dp, end = 8.dp)
                    .offlineUnavailableContent(offlineUnavailable),
            ) {
                BeatReactiveTrackTitle(
                    text = song.title,
                    songId = song.id,
                    subtitle = song.spotifyTrackId,
                    isCurrent = isCurrent,
                    isPlaying = playing,
                    color = ZiroTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier,
                    playingColor = Color.Unspecified,
                    maxLines = 0,
                )
                // A file on the phone may name no artist; its title then stands in the middle.
                if (addedHere) {
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        EngineMark(song.url, Modifier.padding(end = 5.dp))
                        ArtistLine(song.singer)
                    }
                } else if (song.singer.isNotBlank()) {
                    ArtistLine(song.singer, Modifier.padding(top = 2.dp))
                }
                // Shared playlists name the person who added each song.
                if (addedBy != null) AddedByLine(addedBy)
                if (detail != null) {
                    Text(
                        text = detail,
                        modifier = Modifier.padding(top = 2.dp),
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        inlineContent = SourceLineMarks,
                    )
                }
            }
            // Queued, saving, just saved, failed, or saved earlier.
            TrackDownloadMark(
                url = song.url,
                isDownloaded = isDownloaded,
                modifier = Modifier.padding(end = 4.dp),
            )
            if (showSavedIn) {
                SavedInTrackControl(song, LocalContext.current)
            }
            Icon(
                painter = rowIcon(R.drawable.ic_dots),
                contentDescription = Lang.t("Track options"),
                tint = ZiroTextSecondary,
                modifier = Modifier
                    .size(44.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onMenu,
                    )
                    .padding(12.dp),
            )
        }
    }
}

@Composable
private fun ArtistLine(artists: String, modifier: Modifier = Modifier) {
    Text(
        text = Lang.name(artists),
        modifier = modifier,
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

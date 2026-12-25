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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.Locale

/**
 * The field a playlist's tracks are ordered by. [CUSTOM] keeps the order Spotify returns.
 * [defaultDescending] is the direction a field takes when it is first chosen: newest
 * first for [ADDED], and the usual ascending order for the others.
 */
enum class PlaylistSortField(
    val label: String,
    val description: String,
    val defaultDescending: Boolean = false,
) {
    CUSTOM("Custom order", "The playlist's own order"),
    ADDED("Recently added", "When each track was added to the playlist", defaultDescending = true),
    TITLE("Title", "Track names"),
    ARTIST("Artist", "Artist names"),
    ALBUM("Album", "Album names"),
    DURATION("Duration", "Track length"),
}

/**
 * A playlist sort choice: a [field] and whether it runs [descending]. A custom
 * order has no direction; the flag is ignored for it.
 */
data class PlaylistSort(val field: PlaylistSortField, val descending: Boolean = false) {
    /** The stored form, `FIELD:ASC` or `FIELD:DESC`. */
    fun key(): String = field.name + if (descending) ":DESC" else ":ASC"

    /** The short label shown on the sort control. */
    fun label(): String = when (field) {
        PlaylistSortField.CUSTOM -> Lang.t("Sort")
        else -> Lang.t(field.label) + if (descending) " ↓" else " ↑"
    }

    /** What the direction means for this field, shown in the sort sheet. */
    fun directionText(): String = when {
        field == PlaylistSortField.ADDED -> if (descending) "Newest first" else "Oldest first"
        descending -> "Descending"
        else -> "Ascending"
    }

    companion object {
        /** Restores a stored key, or the custom order when the key is missing or unknown. */
        fun fromKey(key: String?): PlaylistSort {
            val parts = key?.split(":") ?: return PlaylistSort(PlaylistSortField.CUSTOM)
            val field = PlaylistSortField.entries.firstOrNull { it.name == parts.getOrNull(0) }
                ?: return PlaylistSort(PlaylistSortField.CUSTOM)
            return PlaylistSort(field, descending = parts.getOrNull(1) == "DESC")
        }
    }
}

/**
 * Remembers the sort choice of each playlist in the app's own preferences file.
 * The choice is keyed by the Spotify playlist id.
 */
object PlaylistSortStore {
    private const val PREFS = "spotishit_playlist_sort"

    /** Returns the sort saved for [playlistId], or the custom order. */
    fun load(context: Context, playlistId: String): PlaylistSort =
        PlaylistSort.fromKey(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(playlistId, null))

    /** Saves [sort] for [playlistId]. */
    fun save(context: Context, playlistId: String, sort: PlaylistSort) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(playlistId, sort.key()).apply()
    }
}

/**
 * The sort orders offered for a list. An album leaves out "Recently added" and "Album", which
 * mean nothing for one album's own songs; its custom order is the album's track order.
 */
fun playlistSortFields(album: Boolean): List<PlaylistSortField> =
    if (album) PlaylistSortField.entries.filter { it != PlaylistSortField.ADDED && it != PlaylistSortField.ALBUM }
    else PlaylistSortField.entries

/**
 * The choices of the Sort by sheet. A playlist offers the official app's five; Duration is listed
 * only while it is the playlist's current order, so the choice stays visible and can be changed.
 * An album offers its own list ([playlistSortFields]).
 */
internal fun sortSheetFields(album: Boolean, current: PlaylistSort): List<PlaylistSortField> =
    if (album) {
        playlistSortFields(true)
    } else {
        playlistSortFields(false).filter { it != PlaylistSortField.DURATION || current.field == it }
    }

/**
 * Orders the tracks of a playlist. Text fields compare case-insensitively.
 * Ties keep the playlist's own order, because the sort is stable. Tracks with no
 * known added date (a null [SongsModel.addedAt]) follow the dated tracks in both
 * directions, so an unknown date never moves a track to the front. When no date tells the
 * tracks apart, newest first is the list's own order and oldest first is that order reversed.
 *
 * [newestFirst] is set for a list whose own order is already newest first (Liked Songs): its
 * date order is then the list's order, which also holds for tracks stored without a date.
 */
fun sortPlaylistSongs(songs: List<SongsModel>, sort: PlaylistSort, newestFirst: Boolean = false): List<SongsModel> {
    val ordered: List<SongsModel> = when (sort.field) {
        PlaylistSortField.CUSTOM -> return songs
        PlaylistSortField.ADDED -> return when {
            !newestFirst && songs.any { it.addedAt != songs[0].addedAt } -> sortByAddedAt(songs, sort.descending)
            sort.descending -> songs
            else -> songs.reversed()
        }
        PlaylistSortField.TITLE -> songs.sortedBy { it.title.lowercase(Locale.ROOT) }
        PlaylistSortField.ARTIST -> songs.sortedBy { it.singer.lowercase(Locale.ROOT) }
        PlaylistSortField.ALBUM -> songs.sortedBy { it.album.lowercase(Locale.ROOT) }
        PlaylistSortField.DURATION -> songs.sortedBy { it.durationMs }
    }
    return if (sort.descending) ordered.reversed() else ordered
}

/** Orders dated tracks by [SongsModel.addedAt] and appends the undated ones in their own order. */
private fun sortByAddedAt(songs: List<SongsModel>, descending: Boolean): List<SongsModel> {
    val dated = songs.filter { it.addedAt != null }
    val undated = songs.filter { it.addedAt == null }
    val ordered = if (descending) dated.sortedByDescending { it.addedAt } else dated.sortedBy { it.addedAt }
    return ordered + undated
}

/**
 * Bottom sheet that lists the playlist sort fields, in the layout of the official app's "Sort by"
 * sheet ([SortBySheet]). Choosing a field starts it in its default direction (newest first for
 * Recently added). The chosen field's direction is a button beside the check, and choosing the
 * field again does the same: both turn the order around. The custom order has no direction.
 */
@Composable
fun PlaylistSortSheet(current: PlaylistSort, onSelect: (PlaylistSort) -> Unit, onDismiss: () -> Unit, album: Boolean = false) {
    SortBySheet(
        rows = sortSheetFields(album, current).map { field ->
            val selected = current.field == field
            val next = if (selected && field != PlaylistSortField.CUSTOM) {
                PlaylistSort(field, descending = !current.descending)
            } else {
                PlaylistSort(field, descending = field.defaultDescending)
            }
            SortSheetRow(
                label = field.label,
                selected = selected,
                direction = if (selected && field != PlaylistSortField.CUSTOM) current.directionText() else null,
                descending = if (selected && field != PlaylistSortField.CUSTOM) current.descending else null,
            ) { onSelect(next) }
        },
        onDismiss = onDismiss,
    )
}

/**
 * One choice of a [SortBySheet]: its label, whether it is chosen, the words beside it, and its
 * action. With [descending] set the words are a direction, shown as a button with an arrow.
 */
internal class SortSheetRow(
    val label: String,
    val selected: Boolean,
    val direction: String?,
    val descending: Boolean? = null,
    val onClick: () -> Unit,
)

/** Whether the sheet stays open after [next] is chosen: it does when only the direction of [current] changed, so it can be turned back. */
internal fun sortSheetStays(current: PlaylistSort, next: PlaylistSort): Boolean =
    next.field == current.field && next.descending != current.descending

/** The direction of the chosen order as a button: an arrow that turns over, and what the direction means. */
@Composable
private fun SortDirectionButton(text: String, descending: Boolean, onClick: () -> Unit) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (descending) 0f else 180f, label = "Direction")
    Row(
        Modifier
            .padding(end = 10.dp)
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .background(AppPalette.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(13.dp).graphicsLayer { rotationZ = turn }) {
            val stroke = 1.8.dp.toPx()
            val x = size.width / 2
            val cap = androidx.compose.ui.graphics.StrokeCap.Round
            drawLine(AppPalette, Offset(x, size.height * 0.06f), Offset(x, size.height * 0.92f), stroke, cap)
            drawLine(AppPalette, Offset(x, size.height * 0.92f), Offset(size.width * 0.12f, size.height * 0.54f), stroke, cap)
            drawLine(AppPalette, Offset(x, size.height * 0.92f), Offset(size.width * 0.88f, size.height * 0.54f), stroke, cap)
        }
        Text(text, Modifier.padding(start = 7.dp), color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * A sheet in the layout of the official app's "Sort by" sheet: a short heading ([title]), then
 * one plain row per choice; the chosen row is drawn in the accent colour with its direction and
 * a check. Sizes follow the official app's sheet: the title centred 47 dp below the sheet's top
 * edge, then 48 dp rows with their text 12 dp from the edge. The rows scroll when the screen is
 * too short for all of them (car head units).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SortBySheet(rows: List<SortSheetRow>, onDismiss: () -> Unit, title: String = "Sort by") {
    com.music.spotui.ui.components.AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ZiroSurface,
        shape = PlaylistSheetShape,
        dragHandle = { PlaylistSheetHandle() },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Text(
                com.music.spotui.stream.Lang.t(title),
                Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 15.dp),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            rows.forEach { row ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clickable(onClick = row.onClick)
                        .padding(start = 12.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        com.music.spotui.stream.Lang.t(row.label),
                        modifier = Modifier.weight(1f),
                        color = if (row.selected) AppPalette else ZiroTextPrimary,
                        fontSize = 16.sp,
                        maxLines = 1,
                    )
                    if (row.direction != null && row.descending != null) {
                        SortDirectionButton(com.music.spotui.stream.Lang.t(row.direction), row.descending, row.onClick)
                    } else if (row.direction != null) {
                        Text(
                            com.music.spotui.stream.Lang.t(row.direction),
                            modifier = Modifier.padding(end = 12.dp),
                            color = if (row.selected) AppPalette else ZiroTextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                    if (row.selected) {
                        androidx.compose.material3.Icon(
                            PlaylistGlyphs.Check,
                            contentDescription = com.music.spotui.stream.Lang.t("Selected"),
                            tint = AppPalette,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

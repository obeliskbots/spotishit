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
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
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
        PlaylistSortField.CUSTOM -> "Sort"
        else -> field.label + if (descending) " ↓" else " ↑"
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
 * Orders the tracks of a playlist. Text fields compare case-insensitively.
 * Ties keep the playlist's own order, because the sort is stable. Tracks with no
 * known added date (a null [SongsModel.addedAt]) follow the dated tracks in both
 * directions, so an unknown date never moves a track to the front.
 */
fun sortPlaylistSongs(songs: List<SongsModel>, sort: PlaylistSort): List<SongsModel> {
    val ordered: List<SongsModel> = when (sort.field) {
        PlaylistSortField.CUSTOM -> return songs
        PlaylistSortField.ADDED -> return sortByAddedAt(songs, sort.descending)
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
 * Bottom sheet that lists the playlist sort fields. Choosing a field starts it in
 * its default direction (newest first for Recently added). Choosing the field that
 * is already selected toggles its direction. The custom order has no direction.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSortSheet(current: PlaylistSort, onSelect: (PlaylistSort) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ZiroSurface,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                "Sort this playlist",
                Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                color = ZiroTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Black,
            )
            PlaylistSortField.entries.forEach { field ->
                val selected = current.field == field
                val next = if (selected && field != PlaylistSortField.CUSTOM) {
                    PlaylistSort(field, descending = !current.descending)
                } else {
                    PlaylistSort(field, descending = field.defaultDescending)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(next) }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            field.label,
                            color = if (selected) AppPalette else ZiroTextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(field.description, color = ZiroTextSecondary, fontSize = 13.sp)
                    }
                    if (selected && field != PlaylistSortField.CUSTOM) {
                        Text(
                            current.directionText(),
                            color = AppPalette,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

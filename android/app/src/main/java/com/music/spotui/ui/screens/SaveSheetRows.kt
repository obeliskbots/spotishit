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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.additions.Additions
import com.music.spotui.library.FindText
import com.music.spotui.library.FolderTree
import com.music.spotui.library.LibraryFolder
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.FolderTile
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SaveMark
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** The sheet's colours, sampled from the official app's: the sheet, the find field and Sort. */
internal val PickerSheet = Color(0xFF1F1F1F)
private val PickerField = Color(0xFF292929)
private val PickerSort = Color(0xFF3F3F3F)

// The measures of the official app's sheet. The parts that belong to the full sheet only (the row
// with Cancel and Done, and the find field) have fixed heights, because the low sheet closes up
// the space they take.
internal val SaveHandleHeight = 24.dp
internal val SaveTopBarHeight = 40.dp
internal val SaveHeadHeight = 65.dp
internal val SaveRowHeight = 64.dp
internal val SaveFindHeight = 73.dp

/** Stands for the open folder while the playlists of others are listed. */
internal const val OF_OTHERS = "of-others"

/** Rows of the list glide to their new place when a playlist joins Saved in. */
internal val LazyItemScope.RowMotion: Modifier
    get() = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = tween(90), placementSpec = tween(220))

/** A row of the list beneath the find field: a playlist, or a folder that opens to its playlists. */
internal sealed interface Offered {
    val key: String

    data class Playlist(val choice: PlaylistPicker.Choice) : Offered {
        override val key: String get() = choice.id
    }

    data class Folder(val folder: LibraryFolder) : Offered {
        override val key: String get() = "folder:" + folder.id
    }

    /** The row that opens the [count] playlists of others. */
    data class OfOthers(val count: Int) : Offered {
        override val key: String get() = OF_OTHERS
    }
}

/**
 * The rows beneath the find field, from the playlists [list]. Those under Saved in ([listed]) are
 * left out. A search looks through every playlist. Without one, a playlist in a folder is offered
 * in that folder only, and each folder stands where the first of its playlists would; [folder] is
 * the folder that is open. The playlists of others come after all of these: behind one row, or on
 * their own once that row was opened ([ofOthers]).
 */
internal fun offered(
    list: List<PlaylistPicker.Choice>?,
    listed: Set<String>,
    needle: String,
    tree: FolderTree,
    folder: LibraryFolder?,
    ofOthers: Boolean = false,
): List<Offered> {
    val (kept, rest) = list.orEmpty().filter { it.id !in listed }.partition { it.kept }
    if (needle.isNotEmpty()) {
        val find = FindText(needle)
        return (rest + kept).filter { find.isIn(it.name) }.map(Offered::Playlist)
    }
    if (ofOthers) return kept.map(Offered::Playlist)
    val out = LinkedHashMap<String, Offered>()
    for (choice in rest) {
        var row: Offered? = Offered.Playlist(choice)
        var above = tree.folderOf(choice.id)
        while (above?.id != folder?.id) {
            if (above == null) {
                // The playlist is not inside the open folder.
                row = null
                break
            }
            row = Offered.Folder(above)
            above = tree.folder(above.parent)
        }
        if (row != null) out.putIfAbsent(row.key, row)
    }
    if (kept.isNotEmpty() && folder == null) out[OF_OTHERS] = Offered.OfOthers(kept.size)
    return out.values.toList()
}

/** The grabber of the save sheet, in the 24 dp above its content. */
@Composable
internal fun SaveSheetHandle() {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = 10.dp)
            .size(width = 36.dp, height = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(ZiroTextSecondary.copy(alpha = 0.55f)),
    )
}

/** The find field and the Sort control above the list of other playlists. */
@Composable
internal fun FindAndSort(query: String, enabled: Boolean, onQuery: (String) -> Unit, onSort: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(SaveFindHeight).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 34.dp).clip(RoundedCornerShape(4.dp)).background(PickerField).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
            Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(Lang.t("Find playlist"), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    enabled = enabled,
                    textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    cursorBrush = SolidColor(ZiroRed),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = Lang.t("Find playlist") },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .heightIn(min = 34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(PickerSort)
                .clickable(enabled = enabled, role = Role.Button, onClick = onSort)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(Lang.t("Sort"), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** The Liked Songs row: the gradient tile with a heart, and its check or plus. */
@Composable
internal fun LikedRow(checked: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    PickerRow(
        title = Lang.t("Liked Songs"),
        subtitle = null,
        checked = checked,
        modifier = modifier,
        onClick = onToggle,
        tile = {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF470CF3), Color(0xFF8A8FE0), Color(0xFFB8DBDB)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        },
    )
}

/** A row that opens to the playlists inside it. */
@Composable
internal fun FolderRow(name: String, subtitle: String, modifier: Modifier, onOpen: () -> Unit) {
    PickerRow(
        title = name,
        subtitle = subtitle,
        modifier = modifier,
        onClick = onOpen,
        tile = { FolderTile(48.dp) },
        trailing = {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
        },
    )
}

/** One playlist row: its cover, name and song count, and its check or plus. */
@Composable
internal fun ChoiceRow(choice: PlaylistPicker.Choice, checked: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    // The library list carries no song counts: a row shows the last one known and reads it again.
    val listed by produceState(PlaylistPicker.knownSongs(choice), choice) { value = PlaylistPicker.count(choice) }
    val songs = listed?.let { it + Additions.extra(choice.id) }
    PickerRow(
        title = choice.name,
        subtitle = when (songs) {
            null -> Lang.t("Playlist")
            1 -> Lang.t("1 song")
            else -> Lang.format("{} songs", songs)
        },
        checked = checked,
        modifier = modifier,
        onClick = onToggle,
        tile = {
            ResilientArtworkImage(
                url = choice.cover,
                compact = true,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)),
            )
        },
    )
}

/** One row of the sheet, [SaveRowHeight] tall, or more with large text. [checked] gives it a check or plus; null gives it none. */
@Composable
internal fun PickerRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    checked: Boolean? = null,
    trailing: (@Composable () -> Unit)? = null,
    tile: @Composable () -> Unit,
) {
    val state = checked?.let { Lang.t(if (it) "Added" else "Not added") }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = SaveRowHeight)
            .clickable(role = if (checked != null) Role.Checkbox else Role.Button, onClick = onClick)
            .then(if (state != null) Modifier.semantics { stateDescription = state } else Modifier)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tile()
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 12.dp)) {
            Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (checked != null) SaveMark(checked, 23.dp, off = ZiroTextSecondary, on = ZiroRed, line = 1.6.dp, quick = true)
        if (trailing != null) trailing()
    }
}

/** The Sort by panel over the sheet: the three orders, the current one in the accent colour. */
@Composable
internal fun SortChooser(current: PlaylistPicker.Order, onPick: (PlaylistPicker.Order) -> Unit, onDismiss: () -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
    ) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(Color(0xFF242424))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 10.dp, bottom = 18.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(ZiroTextSecondary.copy(alpha = 0.55f)),
            )
            Text(
                Lang.t("Sort by"),
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
            )
            PlaylistPicker.Order.entries.forEach { option ->
                val selected = option == current
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clickable(role = Role.RadioButton) { onPick(option) }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        Lang.t(option.label),
                        color = if (selected) ZiroRed else ZiroTextPrimary,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Canvas(Modifier.size(18.dp)) {
                            val w = size.width
                            val stroke = 2.dp.toPx()
                            drawLine(ZiroRed, Offset(w * 0.1f, w * 0.55f), Offset(w * 0.38f, w * 0.82f), stroke, StrokeCap.Round)
                            drawLine(ZiroRed, Offset(w * 0.38f, w * 0.82f), Offset(w * 0.92f, w * 0.2f), stroke, StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }
}

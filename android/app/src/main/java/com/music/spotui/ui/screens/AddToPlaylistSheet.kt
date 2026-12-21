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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.create.CreateFlow
import com.music.spotui.ui.create.NamePlaylistScreen
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice

/** The sheet's colours, sampled from the official app's: the sheet, the find field and Sort. */
private val PickerSheet = Color(0xFF1F1F1F)
private val PickerField = Color(0xFF292929)
private val PickerSort = Color(0xFF3F3F3F)
private val PickerTile = Color(0xFF333333)

/**
 * The Add to playlist sheet of Select mode and of a playlist's options, laid out like the official
 * app's. It opens over almost the whole screen with Cancel and Done at the top. "Saved in" lists
 * Liked Songs and the playlists that already hold every chosen song, each with a filled check;
 * New playlist creates one and adds the songs to it. Below, Find playlist filters the other
 * playlists, Sort changes their order, and each has an outline plus that turns into a check when
 * tapped. Done (at the top or the floating button) applies the choices: songs are added to the
 * newly checked playlists, removed from the unchecked ones and liked or unliked.
 *
 * [songs] are the chosen songs. [fromId] is the playlist they were chosen in, shown under Saved
 * in when the listener can change it, and [fromRows] the rows its page shows, used to take a
 * failed removal back. A playlist with the id [excludeId] is not offered at all; the whole
 * playlist's songs are offered to other playlists this way, so they cannot be taken out of it
 * by mistake.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(
    songs: List<SongsModel>,
    fromId: String?,
    fromRows: List<SongsModel>,
    onDismiss: () -> Unit,
    excludeId: String? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val trackIds = remember(songs) { songs.map { it.spotifyTrackId }.filter { it.isNotBlank() }.toSet() }
    var order by remember { mutableStateOf(PlaylistPicker.Order.RECENTS) }
    var choices by remember { mutableStateOf(PlaylistPicker.held(order)?.filter { it.id != excludeId }) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sortOpen by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val likedAtStart = remember(songs) { PlaylistPicker.allLiked(context, songs) }
    var liked by remember { mutableStateOf(likedAtStart) }
    // The playlists that held the songs when the list first arrived; they stay under Saved in
    // even when unchecked, as in the official app.
    var savedAtStart by remember { mutableStateOf<Set<String>?>(null) }
    val checked = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(order) {
        failed = false
        val answer = PlaylistPicker.read(context, order)
        answer.onSuccess { read -> choices = read.filter { it.id != excludeId } }
        if (answer.isFailure) {
            if (choices == null) failed = true
            if (order == PlaylistPicker.Order.RECENTLY_ADDED) {
                AppNotice.error(Lang.t("Couldn't sort your playlists by Recently added"))
                order = PlaylistPicker.Order.RECENTS
            }
        }
    }
    val list = choices
    // The library list carries no song counts: each row shows its count once it has been read.
    val counts = remember { mutableStateMapOf<String, Int>() }
    LaunchedEffect(list) {
        if (list != null) counts.putAll(PlaylistPicker.readCounts(list))
    }
    if (list != null && savedAtStart == null) {
        savedAtStart = PlaylistPicker.holding(trackIds, list) + listOfNotNull(fromId?.takeIf { id -> list.any { it.id == id } })
    }
    val saved = savedAtStart.orEmpty()
    fun isChecked(id: String) = checked[id] ?: (id in saved)
    val changed = liked != likedAtStart || checked.any { (id, value) -> value != (id in saved) }

    fun done() {
        val all = choices.orEmpty()
        val addTo = all.filter { isChecked(it.id) && it.id !in saved }
        val removeFrom = all.filter { !isChecked(it.id) && it.id in saved }
        onDismiss()
        PlaylistPicker.apply(
            context,
            songs,
            addTo,
            removeFrom,
            like = if (liked != likedAtStart) liked else null,
            shown = fromId?.let { mapOf(it to fromRows) }.orEmpty(),
        )
    }

    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // The sheet reaches to just under the status bar; the handle above the content takes 32 dp.
    val contentHeight = (windowHeight - statusTop - 8.dp - 32.dp).coerceAtLeast(320.dp)

    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = PickerSheet, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Box(Modifier.fillMaxWidth().height(contentHeight)) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        Lang.t("Cancel"),
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onDismiss).padding(vertical = 8.dp),
                    )
                    Text(
                        Lang.t("Done"),
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(role = Role.Button) { done() }.padding(vertical = 8.dp),
                    )
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    item(key = "saved-head") {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(Lang.t("Saved in"), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(
                                Lang.t("New playlist"),
                                color = ZiroRed,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable(role = Role.Button) { naming = true }.padding(vertical = 6.dp),
                            )
                        }
                    }
                    if (likedAtStart) {
                        item(key = "liked") { LikedRow(liked) { liked = !liked } }
                    }
                    if (list != null) {
                        items(list.filter { it.id in saved }, key = { "saved:" + it.id }) { choice ->
                            ChoiceRow(choice, counts[choice.id] ?: PlaylistPicker.knownSongs(choice), isChecked(choice.id)) { checked[choice.id] = !isChecked(choice.id) }
                        }
                    }
                    item(key = "find") {
                        FindAndSort(query, { query = it }) { sortOpen = true }
                    }
                    if (!likedAtStart && (query.isBlank() || Lang.t("Liked Songs").contains(query.trim(), ignoreCase = true))) {
                        item(key = "liked-other") { LikedRow(liked) { liked = !liked } }
                    }
                    when {
                        list == null && failed -> item(key = "failed") {
                            Text(
                                Lang.t("Couldn't load your playlists."),
                                color = ZiroTextSecondary,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(20.dp),
                            )
                        }
                        list == null -> item(key = "loading") {
                            Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                            }
                        }
                        else -> {
                            val needle = query.trim()
                            val others = list.filter { it.id !in saved && (needle.isEmpty() || it.name.contains(needle, ignoreCase = true)) }
                            items(others, key = { it.id }) { choice ->
                                ChoiceRow(choice, counts[choice.id] ?: PlaylistPicker.knownSongs(choice), isChecked(choice.id)) { checked[choice.id] = !isChecked(choice.id) }
                            }
                        }
                    }
                    item(key = "new") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { naming = true }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)).background(PickerTile), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(26.dp))
                            }
                            Text(Lang.t("New playlist"), color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = changed,
                enter = fadeIn(tween(140)) + slideInVertically(tween(200)) { it / 2 },
                exit = fadeOut(tween(110)) + slideOutVertically(tween(150)) { it / 2 },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
            ) {
                Box(
                    Modifier
                        .height(48.dp)
                        .width(82.dp)
                        .clip(RoundedCornerShape(50))
                        .background(ZiroRed)
                        .clickable(role = Role.Button) { done() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(Lang.t("Done"), color = Color.Black, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (sortOpen) {
                SortChooser(order, onPick = { order = it; sortOpen = false }, onDismiss = { sortOpen = false })
            }
        }
    }
    if (naming) {
        val names = choices.orEmpty().map { it.name }
        NamePlaylistScreen(
            initial = remember(names) { CreateFlow.suggestedName(names) },
            onCreated = { id, name ->
                naming = false
                onDismiss()
                PlaylistPicker.apply(context, songs, listOf(PlaylistPicker.Choice(id, name, "", 0)), emptyList(), null, emptyMap())
                CreateFlow.revision++
            },
            onDismiss = { naming = false },
        )
    }
}

/** The find field and the Sort control above the list of other playlists. */
@Composable
private fun FindAndSort(query: String, onQuery: (String) -> Unit, onSort: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(4.dp)).background(PickerField).padding(horizontal = 8.dp),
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
                    textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    cursorBrush = SolidColor(ZiroRed),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = Lang.t("Find playlist") },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(PickerSort)
                .clickable(role = Role.Button, onClick = onSort)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(Lang.t("Sort"), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** The Liked Songs row: the gradient tile with a heart, and its check or plus. */
@Composable
private fun LikedRow(checked: Boolean, onToggle: () -> Unit) {
    PickerRow(
        title = Lang.t("Liked Songs"),
        subtitle = null,
        checked = checked,
        onToggle = onToggle,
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

/** One playlist row: its cover, name and song count, and its check or plus. */
@Composable
private fun ChoiceRow(choice: PlaylistPicker.Choice, songs: Int?, checked: Boolean, onToggle: () -> Unit) {
    PickerRow(
        title = choice.name,
        subtitle = when (val songs = songs) {
            null -> Lang.t("Playlist")
            1 -> Lang.t("1 song")
            else -> Lang.t("{} songs").replace("{}", songs.toString())
        },
        checked = checked,
        onToggle = onToggle,
        tile = {
            ResilientArtworkImage(
                url = choice.cover,
                compact = true,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)),
            )
        },
    )
}

@Composable
private fun PickerRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onToggle: () -> Unit,
    tile: @Composable () -> Unit,
) {
    val state = Lang.t(if (checked) "Added" else "Not added")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .semantics { stateDescription = state }
            .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tile()
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 12.dp)) {
            Text(title, color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AddMark(checked)
    }
}

/** A filled check in the accent colour when [checked], else a thin outline plus, 23 dp across. */
@Composable
private fun AddMark(checked: Boolean) {
    Canvas(Modifier.size(23.dp)) {
        val stroke = 1.6.dp.toPx()
        val r = size.minDimension / 2f
        if (checked) {
            drawCircle(ZiroRed, r, center)
            val w = size.width
            drawLine(Color.Black, Offset(w * 0.29f, w * 0.52f), Offset(w * 0.44f, w * 0.66f), stroke * 1.3f, StrokeCap.Round)
            drawLine(Color.Black, Offset(w * 0.44f, w * 0.66f), Offset(w * 0.72f, w * 0.37f), stroke * 1.3f, StrokeCap.Round)
        } else {
            drawCircle(ZiroTextSecondary, r - stroke / 2f, center, style = Stroke(stroke))
            val arm = r * 0.5f
            drawLine(ZiroTextSecondary, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), stroke, StrokeCap.Round)
            drawLine(ZiroTextSecondary, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), stroke, StrokeCap.Round)
        }
    }
}

/** The Sort by panel over the sheet: the three orders, the current one in the accent colour. */
@Composable
private fun SortChooser(current: PlaylistPicker.Order, onPick: (PlaylistPicker.Order) -> Unit, onDismiss: () -> Unit) {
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

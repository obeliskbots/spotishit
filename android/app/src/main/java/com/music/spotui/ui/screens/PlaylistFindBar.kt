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

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.zIndex
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.theme.AppSans
import kotlin.math.roundToInt
import androidx.compose.animation.core.tween
import com.music.spotui.di.CoverPaletteColors
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage

/**
 * Whether a playlist find bar is in use: focused or holding a filter. The playlist's sticky bar
 * reads it while drawing and stays hidden meanwhile, because the shortened header would
 * otherwise bring it over the field.
 */
object PlaylistFindState {
    private val active = mutableStateOf(false)

    @JvmStatic
    fun isActive(): Boolean = active.value

    internal fun set(value: Boolean) {
        active.value = value
    }
}

/**
 * The colour of the top edge of a playlist or album header ([playlistAmbience]): the cover's
 * secondary colour under the header's 20 % dark layer. The find bar above the header is filled
 * with it, so the bar and the header read as one surface with no seam between them.
 */
fun playlistTopColor(palette: CoverPaletteColors): Color = lerp(palette.secondary, Color.Black, 0.2f)

/** Where the find field starts under the status bar: below the row of the back control. */
private val FIND_FIELD_TOP = 63.dp

/** Height of the find field, as in the official app. */
private val FIND_FIELD_HEIGHT = 34.dp

/**
 * Space under the status bar that the find row takes while its field is in use: the field and the
 * margin under it. A list's scroll thumb starts below it meanwhile ([ListFastScroller]).
 */
internal val FIND_ROW_IN_USE = FIND_FIELD_TOP + FIND_FIELD_HEIGHT + 10.dp

/**
 * How far the find field reaches into the header's top margin when it is fully shown. The row
 * itself is shorter than the field by this much, so the header (which keeps its own margin under
 * the status bar) sits as close under the field as the official app's does.
 */
private val FIND_FIELD_OVERHANG = 21.dp

/**
 * The pull-down state of the find row above a playlist or album header. The row is part of the
 * list and starts closed. While the list is at its top, pulling down opens it under the finger;
 * scrolling up closes it before the list moves; and when the finger lifts with the row part open,
 * it settles open or closed by the direction of the fling or, without one, by how far it is open.
 * It stays open while the field is in use or holds a filter.
 */
@Stable
internal class FindBarReveal(
    private val listState: LazyListState,
    private val queryState: MutableState<String>,
) {
    /** Height of the open row in pixels; set when the row is composed. */
    internal var full by mutableFloatStateOf(0f)

    /** How much of the row is open, 0 to [full]. */
    internal var shown by mutableFloatStateOf(0f)

    internal fun held(): Boolean = queryState.value.isNotBlank() || PlaylistFindState.isActive()

    /** The nested scroll connection to place on the list. */
    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y >= 0f || shown <= 0f || held()) return Offset.Zero
            val take = minOf(shown, -available.y)
            shown -= take
            return Offset(0f, -take)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (available.y <= 0f || full <= 0f || listState.canScrollBackward) return Offset.Zero
            val take = minOf(full - shown, available.y)
            if (take <= 0f) return Offset.Zero
            shown += take
            return Offset(0f, take)
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            settle(available.y)
            return Velocity.Zero
        }
    }

    private suspend fun settle(velocity: Float) {
        val now = shown
        if (now <= 0f || now >= full || held()) return
        val target = when {
            velocity > SETTLE_FLING -> full
            velocity < -SETTLE_FLING -> 0f
            now > full / 2f -> full
            else -> 0f
        }
        animate(now, target, animationSpec = tween(220, easing = FindSettleEasing)) { value, _ -> shown = value }
    }

    private companion object {
        /** A fling faster than this, in pixels per second, decides the direction on its own. */
        const val SETTLE_FLING = 600f
    }
}

// The row settles on a short decelerating curve, like a list coming to rest.
private val FindSettleEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** The [FindBarReveal] of a playlist or album list; place its [FindBarReveal.connection] on the list. */
@Composable
internal fun rememberFindBarReveal(
    listState: LazyListState,
    queryState: MutableState<String>,
): FindBarReveal {
    val reveal = remember(listState, queryState) { FindBarReveal(listState, queryState) }
    // A filter typed earlier, or a field in use, keeps the row open.
    LaunchedEffect(reveal) {
        snapshotFlow { reveal.held() && reveal.full > 0f }.collect { if (it) reveal.shown = reveal.full }
    }
    return reveal
}

/**
 * Adds the find row shared by playlist and album lists: the field under the back control's row,
 * on the colour of the header's top edge, opened by pulling down ([FindBarReveal]). The row is
 * drawn above the header, so the part of the field that reaches into the header's top margin
 * stays visible and takes taps. [topColor], when given, fills the row instead of the colour
 * worked out from the header's palette.
 */
internal fun LazyListScope.playlistFindBarItem(
    reveal: FindBarReveal,
    queryState: MutableState<String>,
    paletteState: State<CoverPaletteColors>,
    album: Boolean = false,
    topColor: Color? = null,
) {
    item(key = "playlist-search") {
        val density = LocalDensity.current
        val statusTop = WindowInsets.statusBars.getTop(density)
        // Whole pixels: a row that ended inside one would let the page behind it show through as a
        // thin line above the header.
        val full = statusTop + with(density) { (FIND_FIELD_TOP + FIND_FIELD_HEIGHT - FIND_FIELD_OVERHANG).roundToPx() }
        SideEffect { reveal.full = full.toFloat() }
        val overhang = with(density) { FIND_FIELD_OVERHANG.roundToPx() }
        val typingGap = with(density) { 6.dp.roundToPx() }
        val query = queryState.value
        PlaybackPlaylistUi.enter(queryState, null)
        Box(
            Modifier
                .zIndex(1f)
                .acrossPage()
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val open = reveal.shown.coerceIn(0f, reveal.full).roundToInt()
                    val placeable = measurable.measure(
                        constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
                    )
                    // The content is as tall as the open row plus the overhang; it is placed so
                    // that its lower edge stays the overhang below the row's lower edge. While
                    // the field is in use the header folds away, so the row then holds the whole
                    // field and a small margin, and the matching songs start under it.
                    val height = if (reveal.held()) open + overhang + typingGap else open
                    layout(placeable.width, height) { placeable.place(0, open + overhang - placeable.height) }
                },
        ) {
            val fill = topColor ?: playlistTopColor(paletteState.value)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(with(density) { (full + overhang).toDp() })
                    .drawBehind {
                        // The row's own part takes the header's top colour. While the field is in
                        // use no header lies under it, so the overhang and the margin under the
                        // field take it too, down to where the matching songs start.
                        val filled = if (reveal.held()) size.height + typingGap else full.toFloat()
                        drawRect(fill, size = Size(size.width, filled))
                    },
            )
            PlaylistFindBar(
                query = query,
                onQueryChange = { queryState.value = it },
                sort = PlaylistSort(PlaylistSortField.CUSTOM),
                onSortChange = {},
                modifier = Modifier
                    .insidePage()
                    .statusBarsPadding()
                    .padding(start = 16.dp, top = FIND_FIELD_TOP, end = 16.dp)
                    .graphicsLayer {
                        val full = reveal.full
                        // The field fades in over the last stretch of the pull, as it does in the
                        // official app.
                        alpha = if (full <= 0f) 0f else ((reveal.shown / full - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    },
                album = album,
                // Playlists sort from their tool chips and albums from their header, so the row
                // holds only the field.
                sortChips = false,
            )
        }
    }
}

/**
 * The find bar of a playlist: a filter field, 34 dp tall as in the official app, and, with
 * [sortChips], one chip per sort order under it. Tapping a chip sorts by it; tapping the chosen
 * chip again flips its direction (newest or oldest first for Recently added). The field and chips
 * are translucent white, so they take the colour of whatever they sit on: the playlist's header
 * or [playlistTopColor].
 *
 * While the field is in use a Done button clears the filter and closes the keyboard. The field
 * reports its focus to [PlaybackPlaylistUi], which hides the header while the listener types,
 * and whether it is in use to [onEditingChange] and [PlaylistFindState].
 */
@Composable
fun PlaylistFindBar(
    query: String,
    onQueryChange: (String) -> Unit,
    sort: PlaylistSort,
    onSortChange: (PlaylistSort) -> Unit,
    modifier: Modifier = Modifier,
    onEditingChange: (Boolean) -> Unit = {},
    album: Boolean = false,
    sortChips: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val done = PlaybackPlaylistUi.finishEditing()
    val editing = focused || query.isNotEmpty()
    LaunchedEffect(editing) {
        PlaylistFindState.set(editing)
        onEditingChange(editing)
    }
    DisposableEffect(Unit) { onDispose { PlaylistFindState.set(false) } }
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(FIND_FIELD_HEIGHT)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = if (focused) 0.16f else 0.1f))
                    .padding(start = 10.dp, end = 4.dp),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                // The text and its placeholder share one box centred in the row, so the cursor,
                // the typed text and the placeholder sit on the same line.
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(Lang.t(if (album) "Find in album" else "Find in playlist"), color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        cursorBrush = SolidColor(Color.White),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        modifier = PlaybackPlaylistUi.focusTracked(Modifier.fillMaxWidth())
                            .onFocusChanged { focused = it.isFocused },
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = Lang.t("Clear"),
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .clickable { onQueryChange("") }
                            .padding(6.dp),
                    )
                }
            }
            if (editing) {
                // Done is exactly as tall as the field, so the row keeps the field's height and the
                // field stays inside the coloured row above the songs.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .height(FIND_FIELD_HEIGHT)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            done()
                            focusManager.clearFocus()
                        }
                        .padding(horizontal = 10.dp),
                ) {
                    Text(Lang.t("Done"), color = Color.White, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (!sortChips) return@Column
        val sortScroll = rememberScrollState()
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .horizontalFadingEdges(sortScroll)
                .horizontalScroll(sortScroll),
        ) {
            playlistSortFields(album).forEach { field ->
                val selected = sort.field == field
                SortChip(
                    text = when {
                        !selected || field == PlaylistSortField.CUSTOM -> chipLabel(field)
                        field == PlaylistSortField.ADDED -> Lang.t(if (sort.descending) "Newest" else "Oldest")
                        else -> chipLabel(field) + if (sort.descending) " ↓" else " ↑"
                    },
                    selected = selected,
                ) {
                    onSortChange(
                        if (selected && field != PlaylistSortField.CUSTOM) {
                            PlaylistSort(field, descending = !sort.descending)
                        } else {
                            PlaylistSort(field, descending = field.defaultDescending)
                        },
                    )
                }
            }
        }
    }
}

/** Short chip names; the sheet keeps the longer ones. */
private fun chipLabel(field: PlaylistSortField): String = when (field) {
    PlaylistSortField.CUSTOM -> Lang.t("Custom")
    PlaylistSortField.ADDED -> Lang.t("Recently added")
    else -> Lang.t(field.label)
}

/** One sort chip: white when chosen, translucent otherwise. */
@Composable
private fun SortChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.12f))
            .choice(selected)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
    ) {
        Text(
            text,
            color = if (selected) Color(0xFF111111) else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

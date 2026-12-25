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

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.PreloadGridArtwork
import com.music.spotui.ui.extensions.DragHandle
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.ui.window.pageSide
import com.music.spotui.vibes.PageStyles

/**
 * Displays and reorders the same Library items in the one-column list or the grid. [shelf] holds
 * pinned entries shown as a line of large covers above the others; they are not part of [items].
 */
@Composable
internal fun LibraryCollection(
    items: List<LibraryUiItem>,
    grid: Boolean,
    pinnedHeader: (@Composable () -> Unit)?,
    onOpen: (LibraryUiItem) -> Unit,
    onLongPress: (LibraryUiItem) -> Unit,
    onMove: ((String, String) -> Unit)?,
    shelf: List<LibraryUiItem> = emptyList(),
) {
    val style = PageStyles.current
    val motion = rememberEnterMotion()
    val state = rememberLazyGridState()
    val latestMove by rememberUpdatedState(onMove)
    val latestItems by rememberUpdatedState(items)
    val editing = onMove != null
    var draggedKey by remember { mutableStateOf<String?>(null) }
    var dragCenter by remember { mutableStateOf(Offset.Zero) }
    val edgeSize = with(LocalDensity.current) { 48.dp.toPx() }
    val headerItems = (if (pinnedHeader != null) 1 else 0) + (if (shelf.isNotEmpty()) 1 else 0)
    PreloadGridArtwork(state, size = if (grid) null else rowSizes(style.rows).art) { index ->
        latestItems.getOrNull(index - headerItems)?.libraryCover()
    }

    fun move(key: String, target: String) {
        if (key == target) return
        val reorder = latestMove ?: return
        // Keep the viewport on the same rows when the first visible key is moved.
        state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        reorder(key, target)
    }

    fun moveToDragPosition(key: String) {
        val target = state.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != key && it.key != "pinned-group" && it.contains(dragCenter)
        } ?: return
        move(key, target.key as String)
    }

    LaunchedEffect(draggedKey) {
        val key = draggedKey ?: return@LaunchedEffect
        var previousFrame = withFrameNanos { it }
        while (draggedKey == key) {
            val frame = withFrameNanos { it }
            val seconds = (frame - previousFrame).coerceAtMost(32_000_000L) / 1_000_000_000f
            previousFrame = frame
            val layout = state.layoutInfo
            val top = layout.viewportStartOffset + layout.beforeContentPadding
            val bottom = layout.viewportEndOffset - layout.afterContentPadding
            val above = (top + edgeSize - dragCenter.y).coerceAtLeast(0f)
            val below = (dragCenter.y - bottom + edgeSize).coerceAtLeast(0f)
            val speed = (below - above) * 12f
            if (speed != 0f && state.scrollBy(speed * seconds) != 0f) moveToDragPosition(key)
        }
    }

    val side = if (grid) 15.dp else 13.dp
    val beside = if (grid) side else side + pageSide()
    LazyVerticalGrid(
        state = state,
        columns = GridCells.Fixed(if (grid) columnsOnPage(style.columns) else 1),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = beside, top = 4.dp, end = beside, bottom = bottomChromeInset()),
        flingBehavior = com.music.spotui.vibes.rememberStageFling(),
        verticalArrangement = Arrangement.spacedBy(
            when {
                !grid -> rowSizes(style.rows).gap
                style.names -> 16.dp
                else -> if (style.columns >= 4) 8.dp else 12.dp
            },
        ),
        horizontalArrangement = Arrangement.spacedBy(if (style.columns >= 4) 8.dp else 12.dp),
    ) {
        if (pinnedHeader != null) {
            item(key = "pinned-group", contentType = "pinned-header", span = { GridItemSpan(maxLineSpan) }) { pinnedHeader() }
        }
        if (shelf.isNotEmpty()) {
            item(key = "pinned-shelf", contentType = "pinned-shelf", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.enters(motion) { 0 }) { PinnedShelf(shelf, beside, onOpen, onLongPress) }
            }
        }
        itemsIndexed(
            items = items,
            key = { _, item -> item.stableKey },
            contentType = { _, _ -> if (grid) "grid" else "list" },
        ) { index, item ->
            val key = item.stableKey
            val dragging = draggedKey == key
            val placement = if (editing && !dragging) {
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
            } else {
                Modifier
            }
            val drag = if (dragging) {
                Modifier.zIndex(1f)
                    .graphicsLayer {
                        val position = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.center
                        if (position != null) {
                            translationX = if (grid) dragCenter.x - position.x else 0f
                            translationY = dragCenter.y - position.y
                        }
                    }
                    .background(ZiroSurfaceRaised, LookUi.round(10f))
            } else {
                Modifier
            }
            val entering = Modifier.enters(motion) { index + headerItems - state.firstVisibleItemIndex }
            Box(modifier = placement.fillMaxWidth().then(entering).then(drag)) {
                if (grid) {
                    LibraryGridCard(item, onClick = { onOpen(item) }, onLongClick = { onLongPress(item) }, editing = editing, first = index == 0)
                } else {
                    LibraryListRow(item, onClick = { onOpen(item) }, onLongClick = { onLongPress(item) }, editing = editing, first = index == 0)
                }
                if (editing) {
                    Box(
                        modifier = Modifier
                            .align(if (grid) Alignment.TopEnd else Alignment.CenterEnd)
                            .size(48.dp)
                            .semantics {
                                contentDescription = Lang.format("Drag to move {}", item.title)
                                customActions = buildList {
                                    items.getOrNull(index - 1)?.let { previous ->
                                        add(CustomAccessibilityAction(Lang.t("Move earlier")) {
                                            move(key, previous.stableKey)
                                            true
                                        })
                                    }
                                    items.getOrNull(index + 1)?.let { next ->
                                        add(CustomAccessibilityAction(Lang.t("Move later")) {
                                            move(key, next.stableKey)
                                            true
                                        })
                                    }
                                }
                            }
                            .pointerInput(key) {
                                var initialIndex = -1
                                detectDragGestures(
                                    onDragStart = {
                                        val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
                                        if (draggedKey == null && info != null) {
                                            initialIndex = latestItems.indexOfFirst { it.stableKey == key }
                                            dragCenter = info.center
                                            draggedKey = key
                                        }
                                    },
                                    onDrag = { event, delta ->
                                        if (draggedKey == key) {
                                            event.consume()
                                            val layout = state.layoutInfo
                                            val top = (layout.viewportStartOffset + layout.beforeContentPadding).toFloat()
                                            val bottom = (layout.viewportEndOffset - layout.afterContentPadding).toFloat()
                                                .coerceAtLeast(top)
                                            dragCenter = Offset(
                                                if (grid) (dragCenter.x + delta.x).coerceIn(0f, layout.viewportSize.width.toFloat()) else dragCenter.x,
                                                (dragCenter.y + delta.y).coerceIn(top, bottom),
                                            )
                                            moveToDragPosition(key)
                                        }
                                    },
                                    onDragEnd = {
                                        if (draggedKey == key) draggedKey = null
                                    },
                                    onDragCancel = {
                                        if (draggedKey == key) {
                                            latestItems.getOrNull(initialIndex)?.let { move(key, it.stableKey) }
                                            draggedKey = null
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(30.dp).background(ZiroSurfaceRaised, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            DragHandle(if (dragging) AppPalette else ZiroTextSecondary, Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

private val LazyGridItemInfo.center: Offset
    get() = Offset(offset.x + size.width / 2f, offset.y + size.height / 2f)

private fun LazyGridItemInfo.contains(point: Offset): Boolean =
    point.x >= offset.x && point.x < offset.x + size.width &&
        point.y >= offset.y && point.y < offset.y + size.height

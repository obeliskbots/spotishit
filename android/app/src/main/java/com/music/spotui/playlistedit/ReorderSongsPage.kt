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

package com.music.spotui.playlistedit

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.AlertDialog
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.theme.ZiroRed
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import com.music.spotui.ui.screens.SelectionBox
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import com.music.spotui.ui.components.RowDrag
import com.music.spotui.ui.components.haptic
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.alongText
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insideWindow
import com.music.spotui.update.AppNotice

/**
 * The Edit playlist page of a playlist the listener owns, laid out like the official app's: a top
 * bar with the back arrow, the title and Save, then every song with a remove control on the left
 * and a drag handle on the right. A removed song leaves the list at once; songs are dragged by the
 * handle, or held and dragged anywhere on the row, and the list scrolls by itself near its edges.
 * Select at the bottom (or a tap on a song) turns the remove controls into check boxes: the
 * checked songs can then be moved to the top or the bottom together, or removed. Save shows the
 * new playlist at once on the playlist page and sends the change after the page closes: the songs
 * taken out are removed first and then only the songs that changed place are moved. Leaving with
 * unsaved changes asks first.
 */
@Composable
internal fun ReorderSongsPage(target: PlaylistEdit.Target) {
    val context = LocalContext.current
    val view = LocalView.current
    // The songs the playlist page had loaded are listed at once and can be edited right away.
    // The item ids the playlist service needs are read meanwhile; when the songs read match these
    // rows, each row is paired with its item id.
    val preview = remember(target.id) { PlaylistEdit.previewItems(PlaylistEdit.reorderRows) }
    var original by remember(target.id) { mutableStateOf(preview.takeIf { it.isNotEmpty() }) }
    var order by remember(target.id) { mutableStateOf(preview) }
    var itemIds by remember(target.id) { mutableStateOf<Map<String, String>?>(null) }
    var problem by remember(target.id) { mutableStateOf<String?>(null) }
    var attempt by remember(target.id) { mutableIntStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var moving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val changed = original != null && original!!.map { it.uid } != order.map { it.uid }
    // Undo and redo, as in the official app's editor: each removal, drag or group move is one
    // step. The controls replace the title after the first change and stay for the visit.
    val history = remember(target.id) { EditHistory<List<PlaylistEdit.OrderItem>>() }
    var historyVersion by remember(target.id) { mutableIntStateOf(0) }
    var edited by remember(target.id) { mutableStateOf(false) }
    // The order when the drag in progress started; the whole drag is recorded as one step.
    var dragStart by remember { mutableStateOf<List<PlaylistEdit.OrderItem>?>(null) }

    LaunchedEffect(target.id, attempt) {
        problem = null
        PlaylistEdit.orderItems(context, target.id)
            .onSuccess { read ->
                val shown = original
                if (itemIds == null && shown != null && PlaylistEdit.sameSongs(shown, read)) {
                    itemIds = shown.zip(read).associate { (row, item) -> row.uid to item.uid }
                } else {
                    if (itemIds == null && changed) {
                        AppNotice.error(Lang.t("Playlist changed, loaded again"))
                    }
                    original = read
                    order = read
                    picked = emptySet()
                    itemIds = read.associate { it.uid to it.uid }
                    // Steps recorded against the rows listed before no longer apply.
                    history.clear()
                    historyVersion++
                }
            }
            .onFailure {
                problem = if (it is PlaylistEdit.TooLongToReorder) {
                    Lang.format("This playlist has more than {} songs, which is too many to reorder here.", PlaylistEdit.MAX_ORDER_ITEMS)
                } else {
                    Lang.t("Couldn't load the songs of this playlist.")
                }
            }
    }

    fun close() { PlaylistEdit.closeReorder() }
    fun leave() { if (changed) confirmDiscard = true else close() }
    fun endSelect() {
        selecting = false
        moving = false
        picked = emptySet()
    }
    fun back() {
        when {
            moving -> moving = false
            selecting -> endSelect()
            else -> leave()
        }
    }
    // Makes [next] the order and records the order before it as one undo step.
    fun commit(next: List<PlaylistEdit.OrderItem>) {
        if (next.map { it.uid } == order.map { it.uid }) return
        history.record(order)
        historyVersion++
        edited = true
        order = next
    }
    fun undo() {
        val previous = history.undo(order) ?: return
        order = previous
        picked = picked.filterTo(HashSet()) { uid -> previous.any { it.uid == uid } }
        historyVersion++
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun redo() {
        val next = history.redo(order) ?: return
        order = next
        picked = picked.filterTo(HashSet()) { uid -> next.any { it.uid == uid } }
        historyVersion++
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun move(from: Int, to: Int) {
        if (from == to) return
        // During a drag the rows change place at every step; the drag is recorded when it ends.
        if (dragStart != null) order = PlaylistReorder.moved(order, from, to) else commit(PlaylistReorder.moved(order, from, to))
    }
    fun dragBegan() { dragStart = order }
    fun dragEnded() {
        val before = dragStart ?: return
        dragStart = null
        if (before.map { it.uid } != order.map { it.uid }) {
            history.record(before)
            historyVersion++
            edited = true
        }
    }
    fun remove(uid: String) {
        commit(order.filterNot { it.uid == uid })
        picked = picked - uid
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun toggle(uid: String) {
        picked = if (uid in picked) picked - uid else picked + uid
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun movePicked(toTop: Boolean) {
        commit(PlaylistEditLogic.moveGroup(order, toTop) { it.uid in picked })
        moving = false
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun removePicked() {
        commit(order.filterNot { it.uid in picked })
        picked = emptySet()
        moving = false
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }

    BackHandler { back() }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = ZiroSurfaceRaised,
            title = { Text(Lang.t("Discard changes?"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(Lang.t("The songs you removed or moved will stay as they were."), color = ZiroTextSecondary) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; close() }) {
                    Text(Lang.t("Discard"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(Lang.t("Keep editing"), color = ZiroTextSecondary) }
            },
        )
    }
    Dialog(
        onDismissRequest = { back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = false)
        CoversWindowsBelow()
        QuietDialogWindow()
        val appear = remember { Animatable(0f) }
        LaunchedEffect(Unit) { appear.animateTo(1f, tween(100, easing = LinearEasing)) }
        // The page background appears at once and its content fades in over it, as in the
        // official app; leaving cuts straight back to the playlist.
        Column(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .graphicsLayer { alpha = appear.value }
                .insideWindow()
                .navigationBarsPadding(),
        ) {
            EditPageTopBar(
                title = if (selecting) Lang.format("{} selected", picked.size) else Lang.t("Edit playlist"),
                onBack = { back() },
                center = if (edited && !selecting) {
                    {
                        // Read so the controls redraw when a step is recorded or taken.
                        historyVersion
                        UndoRedoPill(canUndo = history.canUndo, canRedo = history.canRedo, onUndo = ::undo, onRedo = ::redo)
                    }
                } else {
                    null
                },
                trailing = {
                    Box(Modifier.heightIn(min = 40.dp).width(72.dp), contentAlignment = Alignment.Center) {
                        if (!selecting) {
                            TextButton(
                                enabled = changed,
                                onClick = {
                                    val before = original ?: return@TextButton
                                    view.haptic(HapticFeedbackConstants.CONFIRM, HapticFeedbackConstants.VIRTUAL_KEY)
                                    // The playlist page shows the new order at once and the save
                                    // goes on after this page closes; its result is reported in
                                    // the notice pill.
                                    PlaylistEdit.saveEdit(context, target.id, PlaylistEdit.reorderRows, before, order, itemIds)
                                    close()
                                },
                            ) {
                                val saveTint by animateColorAsState(
                                    if (changed) ZiroRed else ZiroRed.copy(alpha = 0.4f),
                                    tween(160),
                                    label = "save tint",
                                )
                                Text(
                                    Lang.t("Save"),
                                    color = saveTint,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                },
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    problem != null -> ReorderMessage(problem!!, Lang.t("Try again")) { attempt++ }
                    original == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                    }
                    order.isEmpty() && original.isNullOrEmpty() -> ReorderMessage(Lang.t("This playlist has no songs yet."), null, null)
                    order.isEmpty() -> ReorderMessage(Lang.t("Save to remove every song from this playlist."), null, null)
                    else -> ReorderList(
                        order = order,
                        picked = if (selecting) picked else null,
                        onTap = { uid ->
                            if (!selecting) selecting = true
                            toggle(uid)
                        },
                        onMove = ::move,
                        onRemove = ::remove,
                        onDragStart = ::dragBegan,
                        onDragEnd = ::dragEnded,
                    )
                }
            }
            if (original != null && order.isNotEmpty()) {
                EditBottomBar(
                    selecting = selecting,
                    moving = moving,
                    anyPicked = picked.isNotEmpty(),
                    onSelect = { selecting = true },
                    onClose = { endSelect() },
                    onMove = { moving = true },
                    onRemove = { removePicked() },
                    onBack = { moving = false },
                    onTop = { movePicked(toTop = true) },
                    onBottom = { movePicked(toTop = false) },
                )
            }
        }
    }
}

/** What a song is moved by: the row after a long press, or its handle at once. */
private enum class Grip { ROW, HANDLE }

@Composable
internal fun ReorderList(
    order: List<PlaylistEdit.OrderItem>,
    picked: Set<String>?,
    onTap: (String) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
) {
    val enabled = true
    val list = rememberLazyListState()
    val view = LocalView.current
    val density = LocalDensity.current
    val drag = remember(list) { RowDrag(list) }
    val edge = with(density) { 72.dp.toPx() }
    val fastest = with(density) { 14.dp.toPx() }

    fun applyMove(step: Pair<Int, Int>?) {
        val (from, to) = step ?: return
        // A list keeps its first visible row in place by key; when that row is the one moving,
        // the scroll position is held explicitly so the list does not jump with it.
        val first = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        onMove(from, to)
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        if (from == first || to == first) {
            list.requestScrollToItem(first, offset)
        }
    }

    // While a row is held near an edge, the list scrolls under it and the row keeps changing place.
    val held = drag.key
    LaunchedEffect(held) {
        if (held == null) return@LaunchedEffect
        while (drag.key != null) {
            val speed = drag.edgeSpeed(edge, fastest)
            if (speed != 0f) {
                list.scrollBy(speed)
                applyMove(drag.drag(0f))
            }
            withFrameNanos { }
        }
    }

    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 6.dp)) {
        itemsIndexed(order, key = { _, item -> item.uid }) { index, item ->
            val dragging = drag.key == item.uid
            val lift by animateFloatAsState(if (dragging) 1f else 0f, spring(stiffness = 900f), label = "lift")
            val rowModifier = if (dragging) {
                Modifier.zIndex(1f).graphicsLayer {
                    translationY = drag.shift()
                    scaleX = 1f + 0.02f * lift
                    scaleY = 1f + 0.02f * lift
                    shadowElevation = 18f * lift
                    shape = RoundedCornerShape(10.dp)
                    clip = true
                }
            } else {
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = tween(160))
            }
            ReorderRow(
                item = item,
                position = index + 1,
                count = order.size,
                checked = picked?.let { item.uid in it },
                dragging = dragging,
                modifier = rowModifier
                    .pointerInput(item.uid, enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                if (drag.start(item.uid, Grip.ROW)) {
                                    onDragStart()
                                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                }
                            },
                            onDrag = { change, amount -> change.consume(); applyMove(drag.drag(amount.y)) },
                            onDragEnd = { if (drag.end(Grip.ROW)) { onDragEnd(); view.haptic(HapticFeedbackConstants.GESTURE_END, HapticFeedbackConstants.CLOCK_TICK) } },
                            onDragCancel = { if (drag.end(Grip.ROW)) onDragEnd() },
                        )
                    },
                handle = Modifier.pointerInput(item.uid, enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = {
                            if (drag.start(item.uid, Grip.HANDLE)) {
                                onDragStart()
                                view.haptic(HapticFeedbackConstants.GESTURE_START, HapticFeedbackConstants.LONG_PRESS)
                            }
                        },
                        onDrag = { change, amount -> change.consume(); applyMove(drag.drag(amount.y)) },
                        onDragEnd = { if (drag.end(Grip.HANDLE)) { onDragEnd(); view.haptic(HapticFeedbackConstants.GESTURE_END, HapticFeedbackConstants.CLOCK_TICK) } },
                        onDragCancel = { if (drag.end(Grip.HANDLE)) onDragEnd() },
                    )
                },
                onClick = { onTap(item.uid) },
                onRemove = { if (enabled) onRemove(item.uid) },
                onMoveUp = { if (index > 0) onMove(index, index - 1) },
                onMoveDown = { if (index < order.lastIndex) onMove(index, index + 1) },
            )
        }
    }
}

@Composable
private fun ReorderRow(
    item: PlaylistEdit.OrderItem,
    position: Int,
    count: Int,
    checked: Boolean?,
    dragging: Boolean,
    modifier: Modifier,
    handle: Modifier,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val up = Lang.t("Move up")
    val down = Lang.t("Move down")
    val removeLabel = Lang.t("Remove")
    Row(
        modifier
            .fillMaxWidth()
            .background(if (dragging || checked == true) EditRowChecked else AppBackground)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = "${item.title}, ${item.artist}, $position / $count"
                customActions = listOf(
                    CustomAccessibilityAction(up) { onMoveUp(); true },
                    CustomAccessibilityAction(down) { onMoveDown(); true },
                    CustomAccessibilityAction(removeLabel) { onRemove(); true },
                )
            }
            .padding(start = 0.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The remove control: a minus in a thin circle, as in the official app's editor. In
        // Select mode a check box takes its place.
        if (checked != null) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                SelectionBox(checked = checked)
            }
        } else Box(
            Modifier
                .size(48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onRemove,
                )
                .semantics { contentDescription = removeLabel },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val stroke = 1.6.dp.toPx()
                val r = size.minDimension / 2f - stroke / 2f
                drawCircle(ZiroTextSecondary, r, center, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawLine(ZiroTextSecondary, Offset(center.x - r * 0.5f, center.y), Offset(center.x + r * 0.5f, center.y), stroke, StrokeCap.Round)
            }
        }
        ResilientArtworkImage(
            url = item.cover,
            compact = true,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(Lang.name(item.title), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.artist.isNotBlank()) {
                Text(Lang.name(item.artist), color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(handle.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(20.dp, 14.dp)) {
                val stroke = 2.dp.toPx()
                for (i in 0..2) {
                    val y = size.height * i / 2f
                    drawLine(ZiroTextSecondary, Offset(0f, y.coerceIn(stroke / 2, size.height - stroke / 2)), Offset(size.width, y.coerceIn(stroke / 2, size.height - stroke / 2)), stroke, StrokeCap.Round)
                }
            }
        }
    }
}

/** The fill of the undo and redo pill in the Edit page's top bar, as in the official app. */
private val UndoPillFill = Color(0xFF3E3E3E)

/**
 * The undo and redo controls that take the title's place in the Edit page's top bar after the
 * first change, sized as in the official app: a 96 by 32 dp pill with a curved arrow back on the
 * left and forward on the right. A control with nothing to undo or redo is dimmed.
 */
@Composable
private fun UndoRedoPill(canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit) {
    Row(
        Modifier
            .size(width = 96.dp, height = 32.dp)
            .clip(RoundedCornerShape(50))
            .background(UndoPillFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UndoRedoControl(com.music.spotui.playlistedit.cover.CoverIcons.Undo, Lang.t("Undo"), canUndo, onUndo)
        UndoRedoControl(com.music.spotui.playlistedit.cover.CoverIcons.Redo, Lang.t("Redo"), canRedo, onRedo)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.UndoRedoControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint by animateColorAsState(if (enabled) ZiroTextPrimary else ZiroTextPrimary.copy(alpha = 0.4f), tween(120), label = "undo tint")
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
    }
}

/** The background of a checked song, and of a song being dragged, as in the official app. */
private val EditRowChecked = Color(0xFF1F1F1F)

/** The fill of the bottom controls and of a disabled one. */
private val EditPillFill = Color(0xFF2A2A2A)
private val EditPillDisabledFill = Color(0xFF191919)
private val EditPillDisabledText = Color(0xFF595959)

/**
 * The controls at the bottom of the Edit playlist page, sized as in the official app: a 32 dp
 * Select pill across the page; in Select mode a round close control with Move and Remove, which
 * stay dimmed until a song is checked; and after Move, a round back control with To top and To
 * bottom.
 */
@Composable
private fun EditBottomBar(
    selecting: Boolean,
    moving: Boolean,
    anyPicked: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onMove: () -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
    onTop: () -> Unit,
    onBottom: () -> Unit,
) {
    if (!selecting) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                .heightIn(min = 32.dp)
                .clip(RoundedCornerShape(50))
                .background(EditPillFill)
                .clickable(onClick = onSelect),
            contentAlignment = Alignment.Center,
        ) {
            Text(Lang.t("Select"), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(EditPillFill)
                .clickable(onClick = if (moving) onBack else onClose)
                .semantics { contentDescription = Lang.t(if (moving) "Back" else "Close") },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(12.dp)) {
                val stroke = 1.8.dp.toPx()
                if (moving) {
                    // A chevron pointing back.
                    val w = size.width
                    val h = size.height
                    alongText {
                        drawLine(ZiroTextPrimary, Offset(w * 0.7f, 0f), Offset(w * 0.25f, h / 2f), stroke, StrokeCap.Round)
                        drawLine(ZiroTextPrimary, Offset(w * 0.25f, h / 2f), Offset(w * 0.7f, h), stroke, StrokeCap.Round)
                    }
                } else {
                    drawLine(ZiroTextPrimary, Offset(0f, 0f), Offset(size.width, size.height), stroke, StrokeCap.Round)
                    drawLine(ZiroTextPrimary, Offset(size.width, 0f), Offset(0f, size.height), stroke, StrokeCap.Round)
                }
            }
        }
        if (moving) {
            EditPill(Lang.t("To top"), enabled = anyPicked, onClick = onTop)
            EditPill(Lang.t("To bottom"), enabled = anyPicked, onClick = onBottom)
        } else {
            EditPill(Lang.t("Move"), enabled = anyPicked, onClick = onMove)
            EditPill(Lang.t("Remove"), enabled = anyPicked, onClick = onRemove)
        }
    }
}

@Composable
private fun EditPill(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) EditPillFill else EditPillDisabledFill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) ZiroTextPrimary else EditPillDisabledText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun ReorderMessage(text: String, action: String?, onAction: (() -> Unit)?) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = ZiroTextSecondary, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onAction) {
                Text(action, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

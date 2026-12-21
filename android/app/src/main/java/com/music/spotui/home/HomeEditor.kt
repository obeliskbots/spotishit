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

package com.music.spotui.home

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.music.spotui.home.HomeModules.Arrangement as HomeArrangement
import com.music.spotui.home.HomeModules.Layout
import com.music.spotui.home.HomeModules.Module
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** Height of one block row in the editor, its gap included. Rows share it so a drag can count rows. */
private val ROW_HEIGHT = 66.dp

/**
 * The Home layout editor: Feed or Minimal, ready-made arrangements, and the blocks of the feed,
 * which can be dragged into any order (by the handle, or by holding a row) and shown or hidden.
 * Every change is passed to [onChange] at once, so Home behind the editor follows.
 *
 * The block list is a plain column with rows of one height, so the editor also works inside a
 * scrolling panel (the Customize editor's Home layout part).
 */
@Composable
fun HomeLayoutEditor(
    arrangement: HomeArrangement,
    onChange: (HomeArrangement) -> Unit,
    modifier: Modifier = Modifier,
    onSpotifyRows: (() -> Unit)? = null,
) {
    Column(modifier) {
        SectionLabel("Layout")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Layout.entries.forEach { layout ->
                LayoutCard(
                    layout = layout,
                    selected = arrangement.layout == layout,
                    modifier = Modifier.weight(1f),
                ) { onChange(arrangement.copy(layout = layout)) }
            }
        }
        SectionLabel("Ready-made")
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HomeModules.PRESETS.forEach { preset ->
                PresetCard(preset, selected = preset.arrangement == arrangement) { onChange(preset.arrangement) }
            }
        }
        SectionLabel("Pinned playlists")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeModules.TILE_COUNTS.forEach { count ->
                Pill(Lang.t("{} pills").replace("{}", count.toString()), arrangement.tiles == count) {
                    onChange(arrangement.copy(tiles = count))
                }
            }
        }
        if (arrangement.layout == Layout.MINIMAL) {
            Text(
                Lang.t("Home shows your pinned playlists and a full player below them. The mini player is hidden on Home, so changing the song takes one tap."),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            )
        } else {
            SectionLabel("Blocks", "Drag to move · tap the eye to hide")
            BlockList(arrangement, onChange)
            if (onSpotifyRows != null) {
                Text(
                    Lang.t("Order of Spotify's own rows"),
                    color = AppPalette,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onSpotifyRows)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
        }
        Text(
            Lang.t("Back to the usual Home"),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            modifier = Modifier
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Button) { onChange(HomeModules.DEFAULT) }
                .padding(horizontal = 6.dp, vertical = 8.dp),
        )
    }
}

/** The blocks as rows that can be dragged into another order. */
@Composable
private fun BlockList(arrangement: HomeArrangement, onChange: (HomeArrangement) -> Unit) {
    val view = LocalView.current
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    // The gesture callbacks outlive a composition, so they read the latest arrangement through these.
    val current by rememberUpdatedState(arrangement)
    val change by rememberUpdatedState(onChange)
    val order = arrangement.order
    var held by remember { mutableIntStateOf(-1) }
    var offset by remember { mutableFloatStateOf(0f) }

    fun targetNow(): Int =
        if (held < 0) -1 else (held + Math.round(offset / rowPx)).coerceIn(0, current.order.lastIndex)

    val target = targetNow()
    LaunchedEffect(target) {
        if (held >= 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun drop() {
        val from = held
        val to = targetNow()
        if (from >= 0 && to >= 0 && to != from) {
            val next = current.order.toMutableList()
            next.add(to, next.removeAt(from))
            change(current.copy(order = next))
        }
        held = -1
        offset = 0f
        view.haptic(HapticFeedbackConstants.GESTURE_END, HapticFeedbackConstants.CLOCK_TICK)
    }

    fun move(from: Int, to: Int) {
        val list = current.order
        if (from !in list.indices || to !in list.indices) return
        val next = list.toMutableList()
        next.add(to, next.removeAt(from))
        change(current.copy(order = next))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        order.forEachIndexed { index, module ->
            val dragging = index == held
            // Rows between the held row's place and where it is now make room for it.
            val room = when {
                held < 0 || dragging -> 0f
                held < index && index <= target -> -rowPx
                target <= index && index < held -> rowPx
                else -> 0f
            }
            val shift by animateFloatAsState(room, spring(stiffness = 700f), label = "room")
            val lift by animateFloatAsState(if (dragging) 1f else 0f, spring(stiffness = 900f), label = "lift")
            val hidden = module in arrangement.hidden
            BlockRow(
                module = module,
                hidden = hidden,
                lifted = dragging,
                modifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (dragging) offset else shift
                        scaleX = 1f + 0.025f * lift
                        scaleY = 1f + 0.025f * lift
                        shadowElevation = 20f * lift
                        shape = RoundedCornerShape(14.dp)
                    }
                    .pointerInput(module, index) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { held = index; offset = 0f; view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) },
                            onDrag = { change, amount -> change.consume(); offset += amount.y },
                            onDragEnd = { drop() },
                            onDragCancel = { held = -1; offset = 0f },
                        )
                    }
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(Lang.t("Move up")) { move(index, index - 1); true },
                            CustomAccessibilityAction(Lang.t("Move down")) { move(index, index + 1); true },
                        )
                    },
                handle = Modifier.pointerInput(module, index) {
                    detectDragGestures(
                        onDragStart = { held = index; offset = 0f; view.haptic(HapticFeedbackConstants.GESTURE_START, HapticFeedbackConstants.LONG_PRESS) },
                        onDrag = { change, amount -> change.consume(); offset += amount.y },
                        onDragEnd = { drop() },
                        onDragCancel = { held = -1; offset = 0f },
                    )
                },
                onToggle = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val now = current
                    change(now.copy(hidden = if (module in now.hidden) now.hidden - module else now.hidden + module))
                },
            )
        }
    }
}

@Composable
private fun BlockRow(
    module: Module,
    hidden: Boolean,
    lifted: Boolean,
    modifier: Modifier,
    handle: Modifier,
    onToggle: () -> Unit,
) {
    Box(modifier.fillMaxWidth().height(ROW_HEIGHT).padding(vertical = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .background(if (lifted) GridBackground.copy(alpha = 1f) else GridBackground.copy(alpha = 0.7f))
                .then(if (lifted) Modifier.border(1.dp, AppPalette.copy(alpha = 0.6f), RoundedCornerShape(14.dp)) else Modifier),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = handle
                    .width(48.dp)
                    .fillMaxSize()
                    .semantics { contentDescription = Lang.t("Drag to move {}").replace("{}", Lang.t(module.title)) },
            ) {
                Canvas(Modifier.size(18.dp)) { drawHandle(ZiroTextSecondary) }
            }
            Column(Modifier.weight(1f).graphicsLayer { alpha = if (hidden) 0.45f else 1f }) {
                Text(Lang.t(module.title), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(Lang.t(module.blurb), color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics {
                        contentDescription = Lang.t(module.title)
                        stateDescription = Lang.t(if (hidden) "Hidden" else "Shown")
                    }
                    .clickable(role = Role.Switch, onClick = onToggle),
            ) {
                Canvas(Modifier.size(22.dp)) { drawEye(if (hidden) ZiroTextSecondary else AppPalette, open = !hidden) }
            }
        }
    }
}

@Composable
private fun SectionLabel(title: String, hint: String? = null) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 10.dp)) {
        Text(Lang.t(title), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (hint != null) {
            Text(Lang.t(hint), color = ZiroTextSecondary, fontSize = 12.sp, modifier = Modifier.padding(start = 10.dp, bottom = 1.dp))
        }
    }
}

@Composable
private fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Text(
        label,
        color = if (selected) ZiroBackground else ZiroTextPrimary,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .graphicsLayer { val k = if (pressed) 0.93f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(50))
            .background(if (selected) AppPalette else GridBackground)
            .clickable(interactionSource = source, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
    )
}

/** A layout choice with a small drawing of how Home looks in it. */
@Composable
private fun LayoutCard(layout: Layout, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .graphicsLayer { val k = if (pressed) 0.96f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(16.dp))
            .background(GridBackground)
            .border(2.dp, if (selected) AppPalette else Color.Transparent, RoundedCornerShape(16.dp))
            .clickable(interactionSource = source, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
    ) {
        Canvas(Modifier.width(64.dp).height(96.dp)) { drawLayoutSketch(layout, if (selected) AppPalette else ZiroTextSecondary) }
        Spacer(Modifier.height(8.dp))
        Text(Lang.t(layout.title), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(
            Lang.t(if (layout == Layout.FEED) "Blocks you arrange" else "Pills and the player"),
            color = ZiroTextSecondary,
            fontSize = 11.5.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun PresetCard(preset: HomeModules.Preset, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(
        Modifier
            .width(150.dp)
            .graphicsLayer { val k = if (pressed) 0.95f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) AppPalette.copy(alpha = 0.22f) else GridBackground)
            .border(1.5.dp, if (selected) AppPalette else Color.Transparent, RoundedCornerShape(14.dp))
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(12.dp),
    ) {
        Text(Lang.t(preset.name), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(Lang.t(preset.blurb), color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 2, lineHeight = 15.sp, minLines = 2)
    }
}

/**
 * The editor as its own full-screen page, opened from the end of the Home feed. [onSpotifyRows]
 * opens the settings page that orders Spotify's own rows.
 */
@Composable
fun HomeLayoutDialog(onDismiss: () -> Unit, onSpotifyRows: () -> Unit) {
    val context = LocalContext.current
    HomeModules.init(context)
    val arrangement by HomeModules.state.collectAsState()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(onBack = onDismiss)
        Column(Modifier.fillMaxSize().background(ZiroBackground).statusBarsPadding().navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(Lang.t("Customize Home"), color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(Lang.t("Changes show on Home at once"), color = ZiroTextSecondary, fontSize = 13.sp)
                }
                Text(
                    Lang.t("Done"),
                    color = ZiroBackground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(AppPalette)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                )
            }
            HomeLayoutEditor(
                arrangement = arrangement,
                onChange = { HomeModules.save(context, it) },
                onSpotifyRows = onSpotifyRows,
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Drawings
// ---------------------------------------------------------------------------------------------

private fun DrawScope.drawHandle(color: Color) {
    val w = size.width
    listOf(0.3f, 0.5f, 0.7f).forEach { y ->
        drawLine(color, Offset(w * 0.12f, w * y), Offset(w * 0.88f, w * y), strokeWidth = w * 0.1f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawEye(color: Color, open: Boolean) {
    val w = size.width
    val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round)
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(w * 0.06f, w * 0.5f)
        quadraticTo(w * 0.5f, w * 0.05f, w * 0.94f, w * 0.5f)
        quadraticTo(w * 0.5f, w * 0.95f, w * 0.06f, w * 0.5f)
        close()
    }
    drawPath(path, color, style = stroke)
    drawCircle(color, w * 0.13f, Offset(w * 0.5f, w * 0.5f))
    if (!open) drawLine(color, Offset(w * 0.12f, w * 0.12f), Offset(w * 0.88f, w * 0.88f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
}

/** A phone outline with the layout's parts as blocks. */
private fun DrawScope.drawLayoutSketch(layout: Layout, color: Color) {
    val w = size.width
    val h = size.height
    drawRoundRect(color.copy(alpha = 0.7f), Offset.Zero, size, CornerRadius(w * 0.14f), style = Stroke(width = 2.dp.toPx()))
    val inset = w * 0.12f
    val inner = w - inset * 2
    val pill = Size(inner * 0.47f, h * 0.06f)
    val rows = if (layout == Layout.MINIMAL) 4 else 2
    var y = h * 0.1f
    repeat(rows) {
        drawRoundRect(color, Offset(inset, y), pill, CornerRadius(pill.height / 2))
        drawRoundRect(color, Offset(w - inset - pill.width, y), pill, CornerRadius(pill.height / 2))
        y += pill.height + h * 0.03f
    }
    if (layout == Layout.MINIMAL) {
        val cover = inner * 0.62f
        drawRoundRect(color.copy(alpha = 0.55f), Offset((w - cover) / 2, y + h * 0.03f), Size(cover, cover), CornerRadius(w * 0.05f))
        val py = h * 0.86f
        drawCircle(color, w * 0.07f, Offset(w / 2, py))
        drawCircle(color.copy(alpha = 0.6f), w * 0.04f, Offset(w * 0.28f, py))
        drawCircle(color.copy(alpha = 0.6f), w * 0.04f, Offset(w * 0.72f, py))
    } else {
        y += h * 0.03f
        repeat(2) {
            drawRoundRect(color.copy(alpha = 0.45f), Offset(inset, y), Size(inner, h * 0.05f), CornerRadius(h * 0.02f))
            y += h * 0.07f
            val tile = inner * 0.3f
            listOf(0f, 0.35f, 0.7f).forEach { x -> drawRoundRect(color.copy(alpha = 0.6f), Offset(inset + inner * x, y), Size(tile, tile), CornerRadius(w * 0.03f)) }
            y += tile + h * 0.04f
        }
    }
}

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

package com.music.spotui.vibes

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.spotui.home.HomeModules
import com.music.spotui.home.HomeModules.Module
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.haptic
import com.music.spotui.home.HomeModules.Arrangement as HomeArrangement

/** Height of one block row, its gap included. Rows share it so a drag can count rows. */
private val ROW_HEIGHT = 54.dp

/**
 * The Home layout part: ready-made arrangements drawn as small pages, the look of the pinned
 * playlists and of the covers in the rows, and the blocks of Home, which are dragged into any
 * order by the handle (or by holding a row) and shown or hidden with the eye.
 */
@Composable
internal fun LayoutChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    HomeModules.init(context)
    val arrangement by HomeModules.state.collectAsState()
    val s = PageStyles.current
    fun save(next: HomeArrangement) = editor.change { HomeModules.save(context, next) }

    // An arrangement of the listener's own is the first picture, so the row always shows the one in use.
    val ready = HomeModules.PRESETS
    val pages = if (ready.any { it.arrangement == arrangement }) ready else listOf(HomeModules.Preset("Yours", arrangement)) + ready
    Section(editor, "Layout")
    ChoiceRow(pages, initial = pages.indexOfFirst { it.arrangement == arrangement }.coerceAtLeast(0)) { page ->
        ChoiceTile(
            Lang.t(page.name), page.arrangement == arrangement, onClick = { save(page.arrangement) },
            width = 82.dp, height = 122.dp, corner = 14.dp, fill = Color(palette[0]),
        ) { Canvas(Modifier.fillMaxSize()) { drawHomePage(page.arrangement, s, palette) } }
    }

    Section(editor, "Pinned playlists")
    ChoiceRow(ShortcutStyle.entries, initial = s.shortcuts.ordinal) { style ->
        ChoiceTile(Lang.t(style.label), style == s.shortcuts, onClick = { editor.change { PageStyles.edit(context) { it.copy(shortcuts = style) } } }, width = 100.dp, height = 58.dp, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) { drawShortcuts(style, palette, Offset(size.width * 0.09f, size.height * 0.2f), size.width * 0.82f, size.height * 0.26f, rows = 2) }
        }
    }
    val counts = HomeModules.TILE_COUNTS
    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Segmented(counts.map { it.toString() }, counts.indexOf(arrangement.tiles).coerceAtLeast(0), { save(arrangement.copy(tiles = counts[it])) }, Modifier.fillMaxWidth(), track = Kit.Raised)
    }
    Spacer(Modifier.height(6.dp))
    KitGroup {
        SwitchRow(Lang.t("Liked Songs"), null, arrangement.liked) { on -> save(arrangement.copy(liked = on)) }
    }
    if (arrangement.layout == HomeModules.Layout.MINIMAL) return

    CoverShapes(editor, palette, "Covers", s.homeCovers) { shape -> { it.copy(homeCovers = shape) } }
    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Segmented(CardSize.entries.map { Lang.t(it.label) }, s.homeCards.ordinal, { i -> editor.change { PageStyles.edit(context) { it.copy(homeCards = CardSize.entries[i]) } } }, Modifier.fillMaxWidth(), track = Kit.Raised)
    }
    Section(editor, "Blocks")
    BlockList(arrangement, ::save)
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
        if (held >= 0) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun move(from: Int, to: Int) {
        val list = current.order
        if (from !in list.indices || to !in list.indices || from == to) return
        val next = list.toMutableList()
        next.add(to, next.removeAt(from))
        change(current.copy(order = next))
    }

    fun drop() {
        val from = held
        val to = targetNow()
        held = -1
        offset = 0f
        if (from >= 0) move(from, to)
        view.haptic(HapticFeedbackConstants.GESTURE_END, HapticFeedbackConstants.CLOCK_TICK)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        order.forEachIndexed { index, module ->
            val dragging = index == held
            // Rows between the held row's place and where it is now make room for it.
            val room = when {
                held < 0 || dragging -> 0f
                held < index && index <= target -> -rowPx
                target <= index && index < held -> rowPx
                else -> 0f
            }
            val shift by animateFloatAsState(room, spring(stiffness = 700f), label = "Room")
            val lift by animateFloatAsState(if (dragging) 1f else 0f, spring(stiffness = 900f), label = "Lift")
            BlockRow(
                module = module,
                hidden = module in arrangement.hidden,
                lifted = dragging,
                modifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (dragging) offset else shift
                        scaleX = 1f + 0.025f * lift
                        scaleY = 1f + 0.025f * lift
                    }
                    .pointerInput(module, index) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { held = index; offset = 0f; view.haptic(HapticFeedbackConstants.LONG_PRESS) },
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
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    val now = current
                    change(now.copy(hidden = if (module in now.hidden) now.hidden - module else now.hidden + module))
                },
            )
        }
    }
}

@Composable
private fun BlockRow(module: Module, hidden: Boolean, lifted: Boolean, modifier: Modifier, handle: Modifier, onToggle: () -> Unit) {
    Box(modifier.fillMaxWidth().height(ROW_HEIGHT).padding(vertical = 3.dp)) {
        Row(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(if (lifted) Kit.Line else Kit.Raised),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                handle
                    .width(46.dp)
                    .fillMaxSize()
                    .semantics { contentDescription = Lang.format("Drag to move {}", Lang.t(module.title)) },
                contentAlignment = Alignment.Center,
            ) { Canvas(Modifier.size(17.dp)) { drawHandle(Kit.Muted) } }
            KitText(Lang.t(module.title), 15.5.sp, color = if (hidden) Kit.Faint else Kit.Text, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics {
                        contentDescription = Lang.t(module.title)
                        stateDescription = Lang.t(if (hidden) "Hidden" else "Shown")
                    }
                    .clickable(role = Role.Switch, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) { Canvas(Modifier.size(21.dp)) { drawEye(if (hidden) Kit.Faint else Kit.Text, open = !hidden) } }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Drawings
// ---------------------------------------------------------------------------------------------

/** A Home page with [a]'s blocks in their order, in the colours and cover shapes in use. */
private fun DrawScope.drawHomePage(a: HomeArrangement, s: PageStyle, p: IntArray) {
    val w = size.width
    val left = w * 0.1f
    val inner = w * 0.8f
    val text = Color(p[4])
    val soft = Color(p[5]).copy(alpha = 0.6f)
    val main = Color(p[6])
    val second = Color(p[8])
    var y = w * 0.13f
    fun bar(width: Float, color: Color, height: Float = w * 0.05f) = drawRoundRect(color, Offset(left, y), Size(inner * width, height), CornerRadius(height / 2))
    fun covers(color: Color) {
        val side = inner * 0.34f * (0.75f + 0.25f * s.homeCards.width.value / CardSize.NORMAL.width.value)
        val outline = s.homeCovers.sample(3f).createOutline(Size(side, side), layoutDirection, this)
        bar(0.4f, text.copy(alpha = 0.8f), w * 0.04f)
        y += w * 0.09f
        var x = left
        while (x < w) {
            translate(x, y) { drawOutline(outline, color) }
            x += side + w * 0.05f
        }
        y += side + w * 0.09f
    }
    fun shortcuts() {
        val rows = (a.tiles / 2).coerceAtMost(4)
        drawShortcuts(s.shortcuts, p, Offset(left, y), inner, w * 0.105f, rows)
        y += rows * w * 0.145f + w * 0.04f
    }
    if (a.layout == HomeModules.Layout.MINIMAL) {
        bar(0.5f, text)
        y += w * 0.12f
        shortcuts()
        val cover = inner * 0.6f
        drawRoundRect(second, Offset((w - cover) / 2, y), Size(cover, cover), CornerRadius(w * 0.05f))
        y += cover + w * 0.12f
        drawCircle(text, w * 0.075f, Offset(w / 2, y))
        drawCircle(soft, w * 0.035f, Offset(w * 0.3f, y))
        drawCircle(soft, w * 0.035f, Offset(w * 0.7f, y))
        return
    }
    for (module in a.shown) {
        if (y > size.height) return
        when (module) {
            Module.GREETING -> { bar(0.5f, text); y += w * 0.12f }
            Module.SHORTCUTS -> shortcuts()
            Module.NOW_PLAYING -> {
                val h = w * 0.21f
                drawRoundRect(Color(p[2]), Offset(left, y), Size(inner, h), CornerRadius(w * 0.05f))
                drawRoundRect(second, Offset(left + h * 0.16f, y + h * 0.16f), Size(h * 0.68f, h * 0.68f), CornerRadius(w * 0.025f))
                drawRoundRect(text, Offset(left + h, y + h * 0.3f), Size(inner * 0.36f, h * 0.16f), CornerRadius(h))
                drawRoundRect(soft, Offset(left + h, y + h * 0.56f), Size(inner * 0.24f, h * 0.14f), CornerRadius(h))
                drawCircle(text, h * 0.18f, Offset(left + inner - h * 0.4f, y + h / 2))
                y += h + w * 0.08f
            }
            Module.NEW_RELEASES -> covers(second)
            Module.SPOTIFY_TOP, Module.SPOTIFY -> covers(main)
            // Rows that depend on the listener's extensions are left out of the picture.
            Module.EXTENSIONS, Module.ORPHEON -> Unit
        }
    }
}

/** Pinned playlists in [style]: [rows] lines of two, each [height] tall. */
private fun DrawScope.drawShortcuts(style: ShortcutStyle, p: IntArray, at: Offset, width: Float, height: Float, rows: Int) {
    val gap = height * 0.38f
    val each = Size((width - gap) / 2, height)
    val corner = CornerRadius(if (style == ShortcutStyle.PILLS) height / 2 else if (style == ShortcutStyle.OUTLINE) height * 0.28f else height * 0.12f)
    for (row in 0 until rows) for (side in 0..1) {
        val x = at.x + side * (each.width + gap)
        val y = at.y + row * (height + gap)
        when (style) {
            ShortcutStyle.TILES, ShortcutStyle.PILLS -> drawRoundRect(Color(p[2]), Offset(x, y), each, corner)
            ShortcutStyle.OUTLINE -> drawRoundRect(Color(p[5]).copy(alpha = 0.55f), Offset(x, y), each, corner, style = Stroke(height * 0.07f))
            ShortcutStyle.PLAIN -> Unit
        }
        val inset = if (style == ShortcutStyle.PILLS || style == ShortcutStyle.OUTLINE) height * 0.12f else 0f
        val cover = height - 2 * inset
        val round = when (style) { ShortcutStyle.PILLS -> cover / 2; ShortcutStyle.TILES -> corner.x; else -> cover * 0.22f }
        drawRoundRect(Color(if ((row + side) % 2 == 0) p[6] else p[8]), Offset(x + inset, y + inset), Size(cover, cover), CornerRadius(round))
        drawRoundRect(Color(p[4]), Offset(x + height * 1.18f, y + height * 0.42f), Size((each.width - height * 1.18f) * 0.72f, height * 0.17f), CornerRadius(height))
    }
}

private fun DrawScope.drawHandle(color: Color) {
    val w = size.width
    for (y in floatArrayOf(0.3f, 0.5f, 0.7f)) {
        drawLine(color, Offset(w * 0.12f, w * y), Offset(w * 0.88f, w * y), strokeWidth = w * 0.1f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawEye(color: Color, open: Boolean) {
    val w = size.width
    val path = Path().apply {
        moveTo(w * 0.06f, w * 0.5f)
        quadraticTo(w * 0.5f, w * 0.05f, w * 0.94f, w * 0.5f)
        quadraticTo(w * 0.5f, w * 0.95f, w * 0.06f, w * 0.5f)
        close()
    }
    drawPath(path, color, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round))
    drawCircle(color, w * 0.13f, Offset(w * 0.5f, w * 0.5f))
    if (!open) drawLine(color, Offset(w * 0.12f, w * 0.12f), Offset(w * 0.88f, w * 0.88f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
}

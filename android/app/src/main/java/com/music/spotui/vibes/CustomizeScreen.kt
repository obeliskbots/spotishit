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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.turn
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val OPEN_MS = 420
private const val MOVE_MS = 360

/** One round of the pulse around the marks. */
private const val PULSE_MS = 850

/** Parts small enough that the app is shown enlarged around them while they are edited. */
private val CLOSE_UP = setOf(
    Part.CHIPS, Part.MINI, Part.TABS, Part.LIBRARY_TOP, Part.TITLE, Part.LIKE, Part.SEEK, Part.BUTTONS,
)

/** The parts behind everything else on their page. */
private val BEHIND = setOf(Part.BACKGROUND, Part.LIBRARY_BACKDROP, Part.BACKDROP)

/** Parts whose real control answers a second tap, so its animation can be tried. */
private val TRY_OUT = setOf(Part.CHIPS, Part.TABS)

/**
 * The editor over the app's [stage]: the bar with the pages, the marks on the app's parts and the
 * panel of choices. [onClosed] runs once the app fills the window again.
 */
@Composable
internal fun CustomizeScreen(ui: EditorUi, stage: CustomizeStage, animate: Boolean, onClosed: () -> Unit) {
    val context = LocalContext.current
    val editor = remember(ui) { Editor(ui, context) }
    val shown = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(OPEN_MS, easing = FastOutSlowInEasing)) }

    // The app's own back handlers are registered as its screens appear, and the newest one is asked
    // first, so the editor registers again after each move to stay in front of them.
    var registered by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui.page) {
        delay(150)
        registered++
    }
    key(registered) { BackHandler { if (!editor.back()) editor.done() } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val wide = maxWidth > maxHeight
        val panelWidth = if (wide) (maxWidth * 0.46f).coerceIn(300.dp, 420.dp) else maxWidth
        val panelHeight = if (wide) maxHeight else (maxHeight * 0.43f).coerceIn(290.dp, 420.dp)
        // While a hex code is typed the panel is only as high as the picker's field and code need.
        val typing = !wide && WindowInsets.ime.getBottom(density) > 0
        val top = WindowInsets.statusBars.getTop(density) + with(density) { BAR.toPx() }
        val bottom = WindowInsets.navigationBars.getBottom(density).toFloat()
        val area = with(density) {
            if (wide) Rect(12.dp.toPx(), top + 4.dp.toPx(), width - panelWidth.toPx() - 12.dp.toPx(), height - bottom - 12.dp.toPx())
            else Rect(12.dp.toPx(), top + 4.dp.toPx(), width - 12.dp.toPx(), height - panelHeight.toPx() - bottom - 14.dp.toPx())
        }
        val part = ui.part
        val region = part?.let { CustomizeMode.regions[it] }
        val target = with(density) {
            if (region != null && part in CLOSE_UP) {
                StageFrame.close(area, region, width, height, 26.dp.toPx(), 56.dp.toPx())
            } else {
                StageFrame.whole(area, width, height, 26.dp.toPx())
            }
        }
        val closing = ui.closing
        LaunchedEffect(target, closing) {
            if (closing == Closing.NO) {
                stage.show(target, if (stage.frame == null && !animate) 0L else (if (stage.frame == null) OPEN_MS else MOVE_MS).toLong())
            } else {
                // The app moves to the screen it stays on before it grows back.
                repeat(3) { withFrameNanos { } }
                stage.show(null, OPEN_MS.toLong(), onClosed)
                shown.animateTo(0f, tween(OPEN_MS - 120, easing = FastOutSlowInEasing))
            }
        }
        SideEffect {
            stage.onTap = { point -> tap(editor, point, with(density) { DOT_CLEAR.toPx() } / (stage.frame?.scale ?: 1f)) }
            stage.allowsDrag = { point, across -> scrolls(ui, point, across) }
        }

        PartMarks(ui, stage)
        Column(Modifier.fillMaxWidth().offset { IntOffset(0, (-(1f - shown.value) * top * 1.2f).roundToInt()) }) {
            TopBar(editor)
        }
        StageButtons(editor, area)
        Messages(ui, area)
        Panel(
            editor,
            Modifier
                .align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter)
                .offset {
                    val hidden = 1f - shown.value
                    if (wide) IntOffset((hidden * panelWidth.toPx()).roundToInt(), 0)
                    else IntOffset(0, (hidden * (panelHeight.toPx() + bottom)).roundToInt())
                }
                .then(if (wide) Modifier.fillMaxHeight().padding(top = with(density) { top.toDp() }) else Modifier.fillMaxWidth())
                .width(panelWidth),
            if (wide) null else if (typing) panelHeight.coerceAtMost(TYPING_PANEL) else panelHeight,
        )
        if (ui.searching) SearchResults(editor, Modifier.fillMaxSize().padding(top = with(density) { top.toDp() }))
    }
    if (ui.confirmDiscard) DiscardDialog(editor)
}

private val BAR = 52.dp
private val TYPING_PANEL = 250.dp

/**
 * Opens the part whose dot is at [point], a place in the app's window, or else the part under it.
 * [clear] is the least distance between two dots. Returns true when the app should get the tap too.
 */
private fun tap(editor: Editor, point: Offset, clear: Float): Boolean {
    val ui = editor.ui
    val parts = ui.page.placed
    val dot = parts.filter { it != ui.part }
        .mapNotNull { part -> dotAt(part, parts, CustomizeMode.regions, clear)?.let { part to (it - point).getDistance() } }
        .filter { it.second <= clear / 2 }.minByOrNull { it.second }?.first
    val hit = dot ?: partAt(parts, CustomizeMode.regions, point) ?: return false
    if (hit == ui.part) {
        when (hit) {
            Part.LIKE -> CustomizeMode.likeDemo++
            Part.COVER -> CustomizeMode.skipDemo++
            // The middle of the row is the play button; the others would change what is playing.
            Part.BUTTONS -> return CustomizeMode.regions[hit]?.let { box -> point.x in box.left + box.width * 0.38f..box.left + box.width * 0.62f } == true
            else -> return hit in TRY_OUT && hit != Part.TABS
        }
        return false
    }
    editor.select(hit)
    return false
}

/** The part a tap at [point] opens: the smallest one there, since parts lie on top of each other. */
internal fun partAt(parts: List<Part>, regions: Map<Part, Rect>, point: Offset): Part? =
    parts.filter { regions[it]?.contains(point) == true }.minByOrNull { regions.getValue(it).let { box -> box.width * box.height } }

/**
 * Where the dot of [part] shows. Most dots are in the middle of their part. The effects take the
 * first of [TOP_SPOTS] and a part that lies behind others the first of [OPEN_SPOTS] that is at least
 * [clear] pixels from the dots placed before it, best where nothing covers the part. Null when the
 * part is not on the screen.
 */
internal fun dotAt(part: Part, parts: List<Part>, regions: Map<Part, Rect>, clear: Float): Offset? {
    val box = regions[part] ?: return null
    if (part != Part.DECOR && part !in BEHIND) return box.center
    val others = parts.filter { it !in BEHIND && it != Part.DECOR }.mapNotNull { regions[it]?.center } +
        listOfNotNull(if (part in BEHIND && Part.DECOR in parts) dotAt(Part.DECOR, parts, regions, clear) else null)
    val spots = (if (part == Part.DECOR) TOP_SPOTS else OPEN_SPOTS).map { (x, y) -> Offset(box.left + box.width * x, box.top + box.height * y) }
        .filter { spot -> others.none { (it - spot).getDistance() < clear } }
    return spots.firstOrNull { partAt(parts, regions, it) == part } ?: spots.firstOrNull()
}

/** The dots are at least this far apart on the screen, and a tap within half of it opens a dot's part. */
private val DOT_CLEAR = 36.dp

/** Places for the dot of a part behind others, as shares of its width and height, in the order they are tried. */
private val OPEN_SPOTS = listOf(
    0.65f to 0.5f, 0.88f to 0.12f, 0.65f to 0.25f, 0.9f to 0.62f, 0.9f to 0.38f, 0.5f to 0.06f, 0.5f to 0.88f, 0.5f to 0.95f,
)

/** Places for the dot of the effects within their strip, as shares of its width and height, in the order they are tried. */
private val TOP_SPOTS = listOf(0.5f to 0.5f, 0.25f to 0.5f, 0.75f to 0.5f)

/** Whether a drag from [point] may move the app: bars and the cover react to swipes, which would leave the page or the song. */
private fun scrolls(ui: EditorUi, point: Offset, across: Boolean): Boolean {
    if (ui.page == EditorPage.PLAYING) return !across
    return listOf(Part.MINI, Part.TABS).none { CustomizeMode.regions[it]?.contains(point) == true }
}

/** Cancel, the pages, the search and Done. */
@Composable
private fun TopBar(editor: Editor) {
    val ui = editor.ui
    Box(Modifier.fillMaxWidth().statusBarsPadding().height(BAR)) {
        AnimatedContent(
            ui.searching,
            transitionSpec = {
                if (targetState) (fadeIn(tween(180)) + slideInHorizontally(tween(240)) { it / 3 }) togetherWith fadeOut(tween(110))
                else fadeIn(tween(200)) togetherWith (fadeOut(tween(130)) + slideOutHorizontally(tween(220)) { it / 3 })
            },
            label = "Bar",
        ) { searching ->
            if (searching) {
                SearchField(ui)
            } else {
                Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(Lang.t("Cancel"), { editor.cancel() }) { drawCross(Kit.Text) }
                    PageNames(
                        EditorPage.entries.map { Lang.t(it.title) },
                        ui.page.ordinal,
                        { editor.turn(EditorPage.entries[it]) },
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    IconButton(Lang.t("Search"), { ui.searching = true }) { drawSearch(Kit.Text) }
                    IconButton(Lang.t("Done"), { editor.done() }, fill = Kit.Accent) { drawTick(Color.Black) }
                }
            }
        }
    }
}

/** The control with the names of the pages, in the order of [EditorPage]. */
@Composable
internal fun PageNames(names: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Segmented(
        names,
        selected,
        onSelect,
        modifier = modifier,
        height = 32.dp,
        size = 12.5.sp,
        weights = EditorPage.entries.map { if (it == EditorPage.PLAYING) 1.75f else 1f },
    )
}

/** A round button with a drawn icon. */
@Composable
internal fun IconButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, fill: Color = Color.Transparent, size: Dp = 34.dp, icon: DrawScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, label = "Press")
    Box(
        modifier
            .size(44.dp)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (pressed) 0.75f else 1f }.clip(CircleShape).background(fill),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(19.dp)) { icon() }
        }
    }
}

/** Undo and Redo on the right of the app, once there is something to step through. */
@Composable
private fun StageButtons(editor: Editor, area: Rect) {
    val ui = editor.ui
    Column(
        Modifier
            .offset { IntOffset((area.right - 46.dp.toPx()).roundToInt(), area.top.roundToInt()) }
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val steps = listOf(
            Triple(ui.history.isNotEmpty(), Lang.t("Undo"), false),
            Triple(ui.future.isNotEmpty(), Lang.t("Redo"), true),
        )
        steps.forEach { (on, label, forward) ->
            AnimatedVisibility(on, enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.7f), exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.7f)) {
                IconButton(label, { if (forward) editor.redo() else editor.undo() }, fill = Kit.Raised, size = 38.dp) {
                    if (forward) drawRedo(Kit.Text) else drawUndo(Kit.Text)
                }
            }
        }
    }
}

/**
 * The marks on the app: a dot on every part that can be tapped, and an outline that shows for a
 * moment around the part whose panel has opened. While a panel is open the other parts keep a
 * smaller dot that does not move, so the change itself is what is seen.
 */
@Composable
private fun PartMarks(ui: EditorUi, stage: CustomizeStage) {
    val part = ui.part
    val ring = remember { Animatable(0f) }
    LaunchedEffect(part, ui.page) {
        ring.snapTo(0f)
        if (part == null) return@LaunchedEffect
        delay(MOVE_MS.toLong() / 2)
        ring.animateTo(1f, tween(180))
        delay(700)
        ring.animateTo(0f, tween(420))
    }
    val dots by animateFloatAsState(if (ui.closing == Closing.NO) 1f else 0f, tween(260), label = "Dots")
    val calling by animateFloatAsState(if (part == null) 1f else 0f, tween(260), label = "Calling")
    val clock = rememberStepClock(active = dots > 0f && calling > 0f)
    Canvas(Modifier.fillMaxSize()) {
        val frame = stage.frame ?: return@Canvas
        if (part != null && ring.value > 0f) {
            CustomizeMode.regions[part]?.let { box ->
                val at = frame.place(box).inflate(3.dp.toPx())
                val clip = frame.clip
                val seen = Rect(maxOf(at.left, clip.left + 2f), maxOf(at.top, clip.top + 2f), minOf(at.right, clip.right - 2f), minOf(at.bottom, clip.bottom - 2f))
                if (!seen.isEmpty) {
                    drawRoundRect(Kit.Accent.copy(alpha = ring.value), seen.topLeft, seen.size, CornerRadius(14.dp.toPx()), style = Stroke(2.5.dp.toPx()))
                }
            }
        }
        if (dots > 0f) {
            val r = 16.dp.toPx()
            val size = 0.72f + 0.28f * calling
            val wave = clock?.turn(PULSE_MS) ?: 0f
            for (p in ui.page.placed) {
                if (p == part) continue
                val spot = dotAt(p, ui.page.placed, CustomizeMode.regions, DOT_CLEAR.toPx() / frame.scale) ?: continue
                val at = Offset(frame.x + spot.x * frame.scale, frame.y + spot.y * frame.scale)
                if (!frame.clip.contains(at)) continue
                drawCircle(Kit.Accent.copy(alpha = dots * calling * 0.6f * (1f - wave)), r * (0.4f + 0.6f * wave), at)
                // Three rings, so a dot stands out on any cover and any colour of the page.
                drawCircle(Color.Black.copy(alpha = dots * 0.55f), r * 0.5f * size, at)
                drawCircle(Color.White.copy(alpha = dots), r * 0.41f * size, at)
                drawCircle(Kit.Accent.copy(alpha = dots), r * 0.27f * size, at)
            }
        }
    }
}

/** Short messages over the top of the app. */
@Composable
private fun Messages(ui: EditorUi, area: Rect) {
    val notice = ui.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2400)
            ui.notice = null
        }
    }
    Box(Modifier.fillMaxWidth().offset { IntOffset(0, area.top.roundToInt()) }.padding(top = 12.dp, start = 56.dp, end = 56.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = notice != null,
            enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically { -it / 2 },
        ) {
            Box(
                Modifier.shadow(8.dp, RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0xF02C2C2E)).padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                KitText(notice.orEmpty(), 13.sp, weight = FontWeight.Medium, maxLines = 2, align = TextAlign.Center)
            }
        }
    }
}

/** The panel under the app: the first panel, or one part's choices. */
@Composable
private fun Panel(editor: Editor, modifier: Modifier, height: Dp?) {
    val part = editor.ui.part
    Box(
        modifier
            .clip(RoundedCornerShape(topStart = 22.dp, topEnd = if (height == null) 0.dp else 22.dp))
            .background(Kit.Group)
            .navigationBarsPadding()
            .imePadding()
            .then(if (height == null) Modifier.fillMaxHeight() else Modifier.height(height)),
    ) {
        AnimatedContent(
            targetState = part,
            transitionSpec = {
                val sign = if (targetState != null) 1 else -1
                (slideInHorizontally(tween(260)) { sign * it / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(260)) { -sign * it / 4 } + fadeOut(tween(160)))
            },
            label = "Panel",
        ) { shown -> if (shown == null) StartPanel(editor) else PartPanel(shown, editor) }
    }
}

/** "Discard changes?" in the style of a system alert. */
@Composable
private fun DiscardDialog(editor: Editor) {
    Dialog(onDismissRequest = { editor.ui.confirmDiscard = false }) {
        Column(
            Modifier.width(270.dp).clip(RoundedCornerShape(16.dp)).background(Kit.Raised),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KitText(Lang.t("Discard changes?"), 17.sp, weight = FontWeight.Bold, align = TextAlign.Center, modifier = Modifier.padding(vertical = 22.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Kit.Line))
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                DialogButton(Lang.t("Keep editing"), Kit.Accent, FontWeight.SemiBold, Modifier.weight(1f)) { editor.ui.confirmDiscard = false }
                Box(Modifier.width(0.5.dp).height(48.dp).background(Kit.Line))
                DialogButton(Lang.t("Discard"), Kit.Danger, FontWeight.Medium, Modifier.weight(1f)) { editor.discard() }
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, color: Color, weight: FontWeight, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .height(48.dp)
            .background(if (pressed) Kit.Line else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        KitText(text, 16.sp, color = color, weight = weight)
    }
}

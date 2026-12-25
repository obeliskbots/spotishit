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

import android.app.Activity
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsKit
import com.music.spotui.ui.components.alongText
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.theme.MontserratSans
import kotlinx.coroutines.flow.first

/*
 * The controls of the Customize editor. They use the fixed true-black palette of the Settings
 * screens (SettingsKit), whose layout follows the settings of BitChord (GPL-3.0, credited in
 * NOTICE.md), so the editor looks the same whatever colours the listener picks: only the preview
 * takes the chosen colours. Taps darken or shrink a control slightly and nothing ripples.
 */

/** The fixed colours of the editor, shared with the Settings screens. */
internal object Kit {
    val Background = Color(SettingsKit.BACKGROUND)
    val Group = Color(SettingsKit.GROUP)
    val Raised = Color(SettingsKit.PRESSED)
    val Line = Color(SettingsKit.LINE)
    val Text = Color(SettingsKit.TEXT)
    val Muted = Color(SettingsKit.MUTED)
    val Faint = Color(SettingsKit.FAINT)
    val Accent = Color(SettingsKit.ACCENT)
    val Danger = Color(SettingsKit.DANGER)
    val TrackOff = Color(0xFF39393D)
    val Thumb = Color(0xFF636366)
}

/** Text in the editor's font, which stays Montserrat whatever font the app is set in. */
@Composable
internal fun KitText(
    text: String,
    size: TextUnit,
    color: Color = Kit.Text,
    weight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    align: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    Text(
        text,
        color = color,
        fontSize = size,
        fontWeight = weight,
        fontFamily = MontserratSans,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
        // The Material text style's line height is meant for body text and spaces short
        // descriptions too far apart, so lines are set at 1.3 times the text size by default.
        lineHeight = if (lineHeight == TextUnit.Unspecified) size * 1.3f else lineHeight,
        modifier = modifier,
    )
}

/** A plain text button for the top bar, as Cancel and Done in iOS-style editors. */
@Composable
internal fun BarButton(text: String, strong: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        KitText(
            text,
            16.sp,
            color = (if (strong) Kit.Accent else Kit.Text).copy(alpha = if (pressed) 0.45f else 1f),
            weight = if (strong) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/**
 * An iOS-style segmented control: a dark track with a lighter thumb that slides to the chosen
 * option. [weights] gives options with longer names more room; without it they are equally wide.
 */
@Composable
internal fun Segmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 34.dp,
    track: Color = Kit.Group,
    size: TextUnit = 13.sp,
    weights: List<Float> = List(options.size) { 1f },
) {
    BoxWithConstraints(
        modifier
            .height(height)
            .clip(RoundedCornerShape(10.dp))
            .background(track)
            .padding(2.dp),
    ) {
        val unit = maxWidth / weights.sum()
        val x by animateDpAsState(unit * weights.take(selected).sum(), spring(dampingRatio = 0.8f, stiffness = 600f), label = "Segment")
        val segment by animateDpAsState(unit * weights[selected], spring(dampingRatio = 0.9f, stiffness = 600f), label = "Width")
        Box(
            Modifier
                .offset(x = x)
                .width(segment)
                .fillMaxHeight()
                .shadow(2.dp, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
                .background(Kit.Thumb),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { index, label ->
                val on = index == selected
                Box(
                    Modifier
                        .weight(weights[index])
                        .fillMaxHeight()
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(index) }
                        .semantics { this.selected = on },
                    contentAlignment = Alignment.Center,
                ) {
                    // Shrinks to its segment: names are longer in some languages, and the text size of the phone can be large.
                    BasicText(
                        label,
                        style = TextStyle(
                            color = Kit.Text,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            fontFamily = MontserratSans,
                        ),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        autoSize = shrinkingFrom(size, 7.sp),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

/** An iOS-style switch: green when on, with a white thumb that slides across. */
@Composable
internal fun KitSwitch(checked: Boolean, modifier: Modifier = Modifier, accent: Color = Kit.Accent) {
    val track by animateColorAsState(if (checked) accent else Kit.TrackOff, tween(180), label = "Track")
    val x by animateDpAsState(if (checked) 20.dp else 0.dp, spring(dampingRatio = 0.75f, stiffness = 700f), label = "Thumb")
    Box(modifier.size(51.dp, 31.dp).clip(RoundedCornerShape(50)).background(track).padding(2.dp)) {
        Box(Modifier.offset(x = x).size(27.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(Color.White))
    }
}

/**
 * A thin horizontal track with a round white thumb shared by Customize and Lyrics settings sliders.
 */
@Composable
internal fun KitSliderTrack(
    fraction: Float,
    height: Dp,
    label: String,
    stateText: String? = null,
    onFraction: (Float) -> Unit,
    onFinish: () -> Unit,
) {
    val fractionCb by rememberUpdatedState(onFraction)
    val finishCb by rememberUpdatedState(onFinish)
    val clamped = fraction.coerceIn(0f, 1f)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val widthPx = constraints.maxWidth.toFloat()
        val thumb = 26.dp
        val density = LocalDensity.current
        val thumbPx = with(density) { thumb.toPx() }
        val usable = (widthPx - thumbPx).coerceAtLeast(1f)
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        fun at(x: Float) = ((x - thumbPx / 2) / usable).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(widthPx, rtl) { detectTapGestures { fractionCb(at(it.x)); finishCb() } }
                .pointerInput(widthPx, rtl) {
                    detectHorizontalDragGestures(
                        onDragStart = { fractionCb(at(it.x)) },
                        onDragEnd = { finishCb() },
                        onDragCancel = { finishCb() },
                    ) { change, _ ->
                        change.consume()
                        fractionCb(at(change.position.x))
                    }
                }
                .semantics {
                    contentDescription = label
                    if (stateText != null) stateDescription = stateText
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height / 2
                val line = 4.dp.toPx()
                val x = thumbPx / 2 + clamped * (size.width - thumbPx)
                drawLine(Kit.TrackOff, Offset(thumbPx / 2, y), Offset(size.width - thumbPx / 2, y), line, StrokeCap.Round)
                alongText { drawLine(Kit.Accent, Offset(thumbPx / 2, y), Offset(x, y), line, StrokeCap.Round) }
            }
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = with(density) { (clamped * (widthPx - thumbPx)).toDp() })
                    .size(thumb)
                    .shadow(3.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
    }
}

/** A heading in small capitals above a row of choices, with an optional action on the right. */
@Composable
internal fun SectionHeader(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitText(
            text.uppercase(),
            12.5.sp,
            color = Kit.Muted,
            weight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (action != null) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onAction)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                KitText(action, 13.5.sp, color = Kit.Accent, weight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * A row of choices that scrolls sideways; with [expanded] the same choices wrap onto several
 * lines instead, for "See all". A line then holds as many choices as fit at their [side] width,
 * spread so that the first and the last touch the margins. [initial] is the place of the chosen one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceRow(items: List<T>, expanded: Boolean = false, initial: Int = 0, side: Dp = 72.dp, item: @Composable (T) -> Unit) {
    if (expanded) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val across = ((maxWidth + 8.dp) / (side + 8.dp)).toInt().coerceAtLeast(2)
            // The tiles grow a little to fill the line before the space between them does.
            val scale = ((maxWidth - 12.dp * (across - 1)) / across / side).coerceIn(1f, 1.32f)
            val gap = ((maxWidth - side * scale * across) / (across - 1)).coerceAtLeast(0.dp)
            CompositionLocalProvider(LocalTileScale provides scale) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy((gap - 0.2.dp).coerceAtLeast(0.dp)),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    maxItemsInEachRow = across,
                ) {
                    items.forEach { item(it) }
                }
            }
        }
    } else {
        // The row starts at its first choice and moves only when the chosen one would be cut off,
        // so a short row is never shown part-way through. A choice made elsewhere, such as an added
        // font or Undo, is brought into view the same way.
        val state = rememberLazyListState()
        var placed by remember { mutableStateOf(false) }
        LaunchedEffect(initial) {
            val info = snapshotFlow { state.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
            val item = info.visibleItemsInfo.firstOrNull { it.index == initial }
            val shown = item != null && item.offset >= 0 && item.offset + item.size <= info.viewportEndOffset - info.afterContentPadding
            val first = !placed
            placed = true
            if (shown) return@LaunchedEffect
            if (first) state.scrollToItem(initial, -info.viewportSize.width / 3)
            else state.animateScrollToItem(initial, -info.viewportSize.width / 3)
        }
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items.size) { item(items[it]) }
        }
    }
}

/**
 * For the editor's text fields. The app's window slides up as a whole for the keyboard, which would
 * move the app out of view; with this the window only reports the keyboard's height, and the editor
 * lays its panel out above it. The mode is set each time the field is used, because the system
 * works it out again when the window has been hidden behind another one, such as Settings. The
 * editor puts the former mode back when it closes.
 */
@Composable
internal fun Modifier.roomForKeyboard(): Modifier {
    val view = LocalView.current
    return onFocusChanged { state ->
        if (!state.isFocused) return@onFocusChanged
        val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
        @Suppress("DEPRECATION")
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}

/** How much larger than their usual size the tiles of a [ChoiceRow] are shown. */
private val LocalTileScale = staticCompositionLocalOf { 1f }

/**
 * One visual choice: a picture in a rounded tile (or a circle with [circle]) with its name under
 * it. The chosen tile has a green ring and a check mark; a pressed tile shrinks a little.
 */
@Composable
internal fun ChoiceTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    width: Dp = 72.dp,
    height: Dp = 72.dp,
    corner: Dp = 13.dp,
    circle: Boolean = false,
    fill: Color = Kit.Raised,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.6f, stiffness = 900f), label = "Press")
    val ring by animateFloatAsState(if (selected) 1f else 0f, tween(180), label = "Ring")
    val grow = LocalTileScale.current
    val outer: Shape = if (circle) CircleShape else RoundedCornerShape(corner + 4.dp)
    val inner: Shape = if (circle) CircleShape else RoundedCornerShape(corner)
    Column(
        Modifier
            .width(width * grow)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                this.selected = selected
                stateDescription = Lang.t(if (selected) "Selected" else "Not selected")
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width * grow, height * grow).graphicsLayer { scaleX = scale; scaleY = scale }) {
            Box(
                Modifier
                    .fillMaxSize()
                    .border(2.5.dp, Kit.Accent.copy(alpha = ring), outer)
                    .padding(4.dp)
                    .clip(inner)
                    .background(fill),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
            // The check mark sits on the tile's corner, so the name below keeps the full width.
            if (selected) {
                CheckDot(
                    Modifier
                        .align(if (circle) Alignment.BottomEnd else Alignment.TopEnd)
                        .offset(x = 3.dp, y = if (circle) 3.dp else (-3).dp),
                    size = 19.dp,
                )
            }
        }
        KitText(
            // A line may also end after a hyphen, which Android does not do by itself.
            label.replace("-", "-\u200B"),
            labelSize(label, width.value * grow + 8f),
            color = if (selected) Kit.Text else Kit.Muted,
            weight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            align = TextAlign.Center,
            lineHeight = 14.sp,
            // The name may use most of the space beside the tile before it takes a second line.
            modifier = Modifier.requiredWidth(width * grow + 8.dp).padding(top = 6.dp),
        )
    }
}

/** The size at which the longest word of [label] fits on one line of [width] dp, at most 11.5 sp. */
@Composable
private fun labelSize(label: String, width: Float): TextUnit {
    val longest = label.split(' ', '-').maxOf { it.length }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    // A semi-bold letter of the editor's font is about 0.63 times as wide as the text is high.
    return ((width / (longest * 0.63f).coerceAtLeast(1f)).coerceIn(9f, 11.5f * scale) / scale).sp
}

/** A small green circle with a check mark, next to the name of a chosen tile. */
@Composable
internal fun CheckDot(modifier: Modifier = Modifier, size: Dp = 13.dp) {
    Canvas(modifier.size(size)) {
        // A dark ring keeps the badge apart from whatever it covers.
        drawCircle(Kit.Group)
        drawCircle(Kit.Accent, radius = this.size.minDimension / 2 - 2.dp.toPx())
        val path = Path().apply {
            moveTo(this@Canvas.size.width * 0.28f, this@Canvas.size.height * 0.52f)
            lineTo(this@Canvas.size.width * 0.44f, this@Canvas.size.height * 0.68f)
            lineTo(this@Canvas.size.width * 0.73f, this@Canvas.size.height * 0.36f)
        }
        drawPath(path, Color.Black, style = Stroke(width = this.size.width * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** A choice shown as a word in a pill, for animations the preview demonstrates. */
@Composable
internal fun WordChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(if (selected) Kit.Accent else Kit.Raised, tween(160), label = "Chip")
    Box(
        Modifier
            .height(36.dp)
            .graphicsLayer { val s = if (pressed) 0.95f else 1f; scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(50))
            .background(fill)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        KitText(label, 13.5.sp, color = if (selected) Color.Black else Kit.Text, weight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

/** Word chips in one row that scrolls sideways. */
@Composable
internal fun <T> WordChips(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(options.size) { index ->
            val option = options[index]
            WordChip(label(option), option == selected) { onPick(option) }
        }
    }
}

/** A rounded group of rows, as in Settings. */
@Composable
internal fun KitGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Kit.Raised),
        content = content,
    )
}

/** A row with a switch on the right; tapping anywhere on the row flips it. */
@Composable
internal fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Switch) { onChange(!checked) }
            .semantics(mergeDescendants = true) { stateDescription = Lang.t(if (checked) "On" else "Off") }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            KitText(title, 15.5.sp, maxLines = 2)
            if (detail != null) KitText(detail, 12.5.sp, color = Kit.Muted, maxLines = 3, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
        }
        KitSwitch(checked)
    }
}

/** A row that opens something else, with a chevron on the right. */
@Composable
internal fun LinkRow(title: String, detail: String? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (pressed) Kit.Line else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            KitText(title, 15.5.sp, maxLines = 2)
            if (detail != null) KitText(detail, 12.5.sp, color = Kit.Muted, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
        }
        Canvas(Modifier.size(14.dp)) { drawChevron(Kit.Faint, right = true) }
    }
}

/** A row whose red, centred word undoes or removes something, as in the settings of BitChord. */
@Composable
internal fun DangerRow(title: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        Modifier
            .fillMaxWidth()
            .background(if (pressed) Kit.Line else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        KitText(title, 16.sp, color = Kit.Danger, weight = FontWeight.Medium, align = TextAlign.Center)
    }
}

/** A thin line between rows of a group, inset from the left as in Settings. */
@Composable
internal fun RowDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.6.dp).background(Kit.Line))
}

/** A chevron pointing right, or left when [right] is false; the other way where the layout runs from right to left. */
internal fun DrawScope.drawChevron(color: Color, right: Boolean, stroke: Float = size.minDimension * 0.14f) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        if (right) { moveTo(w * 0.36f, h * 0.18f); lineTo(w * 0.68f, h * 0.5f); lineTo(w * 0.36f, h * 0.82f) }
        else { moveTo(w * 0.64f, h * 0.18f); lineTo(w * 0.32f, h * 0.5f); lineTo(w * 0.64f, h * 0.82f) }
    }
    alongText { drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
}

/** An arrow curling back to the left, for Undo. */
internal fun DrawScope.drawUndo(color: Color) {
    val w = size.width
    val stroke = Stroke(width = w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val path = Path().apply {
        moveTo(w * 0.24f, w * 0.42f)
        lineTo(w * 0.62f, w * 0.42f)
        cubicTo(w * 0.86f, w * 0.42f, w * 0.86f, w * 0.8f, w * 0.62f, w * 0.8f)
        lineTo(w * 0.44f, w * 0.8f)
    }
    drawPath(path, color, style = stroke)
    val head = Path().apply {
        moveTo(w * 0.38f, w * 0.26f)
        lineTo(w * 0.22f, w * 0.42f)
        lineTo(w * 0.38f, w * 0.58f)
    }
    drawPath(head, color, style = stroke)
}

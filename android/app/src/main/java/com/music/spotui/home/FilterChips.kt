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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.power.PowerMode
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.FadingEdgeLength
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.vibes.ChipStyle
import kotlin.math.roundToInt

/** The Wrapped chip gradient: lavender, periwinkle and a warm pale yellow. */
internal val WrappedChipColors = listOf(Color(0xFFA99CFF), Color(0xFF8FB0FF), Color(0xFFF3D98C))

/** The same gradient in deeper tones, for the Wrapped chip's name and outline on a light page. */
private val WrappedChipDeep = listOf(Color(0xFF5B47D8), Color(0xFF2B63D6), Color(0xFF8F6200))

/** The small pictures the Icons style draws beside each filter's name. */
enum class ChipGlyph { ALL, MUSIC, PODCASTS, AUDIOBOOKS, WRAPPED }

/**
 * One button of the Home filter bar: its name, its picture for the Icons style, and whether it is
 * the Wrapped button, which keeps the Wrapped gradient in every style.
 */
@Immutable
data class FilterChipItem(val label: String, val glyph: ChipGlyph, val wrapped: Boolean = false)

/** The filter bar buttons for [facets], in their order, with translated names. */
fun filterChipItems(facets: List<HomeFacet>): List<FilterChipItem> = facets.map { facet ->
    FilterChipItem(Lang.t(facet.label), ChipGlyph.valueOf(facet.name), wrapped = facet == HomeFacet.WRAPPED)
}

/**
 * The colours the filter bar draws with: on Home the colours of the active theme, in the
 * Customize editor the colours being edited, so its preview follows a colour change at once.
 */
@Immutable
data class ChipColors(
    val background: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val outline: Color,
    val highlight: Color,
) {
    /** Text drawn on the accent colour: the background colour on a light accent, white on a dark one. */
    val onAccent: Color get() = if (accent.luminance() > 0.3f) background else Color.White

    /** Whether the page is light, so thin shapes and names need deep colours. */
    val light: Boolean get() = background.luminance() > 0.4f

    companion object {
        /** The colours of a ten-colour [palette] in the role order of ThemeStore.ROLES. */
        fun of(palette: IntArray): ChipColors = ChipColors(
            background = Color(palette[0]),
            surface = Color(palette[2]),
            text = Color(palette[4]),
            muted = Color(palette[5]),
            accent = Color(palette[6]),
            outline = Color(palette[7]),
            highlight = Color(palette[8]),
        )

        /** The colours of the active theme, black mode included. */
        fun theme(): ChipColors = of(IntArray(ThemeStore.DEFAULT.size) { ThemeStore.map(ThemeStore.DEFAULT[it]) })
    }
}

/** Dark text for the light Wrapped gradient. */
private val WrappedInk = Color(0xFF121212)

private val PillShape = CircleShape

/** Space above and below the chips inside the bar, where glows and lines can spill. */
private val BarGutter = 8.dp

/** Whether the Wrapped chip's light has passed across it in this session (Classic style). */
@Volatile
private var wrappedSweepPlayed = false

/**
 * Where the chips sit in the bar and where the marker (the Glass lens, the Segmented thumb and the
 * Tabs line) is. Everything here is read while drawing, so moving the marker redraws the bar
 * without recomposing it.
 */
@Stable
private class ChipBarState {
    /** Each chip's box in the row, in pixels, by position. */
    val bounds = mutableStateMapOf<Int, Rect>()
    var left by mutableFloatStateOf(0f)
    var right by mutableFloatStateOf(0f)
    var top by mutableFloatStateOf(0f)
    var bottom by mutableFloatStateOf(0f)
    var placed by mutableStateOf(false)

    /** 0 while the marker shows the accent colour, 1 while it shows the Wrapped gradient. */
    var wrapped by mutableFloatStateOf(0f)

    fun marker(): Rect = Rect(left, top, right, bottom)

    /**
     * Puts the marker on [target]. A selection does not animate: the marker is on the tapped
     * chip in the same frame the tap is answered in.
     */
    fun moveTo(target: Rect, toWrapped: Boolean) {
        left = target.left
        right = target.right
        top = target.top
        bottom = target.bottom
        wrapped = if (toWrapped) 1f else 0f
        placed = true
    }
}

/**
 * The scroll position that shows a chip spanning [start] to [end] (pixels along the scrolling
 * content) in full, with [margin] to spare at each edge, moving as little as possible from
 * [current]. Returns [current] when the chip already shows; a chip wider than the bar shows its
 * start. The result stays between 0 and [max].
 */
internal fun revealScroll(start: Float, end: Float, current: Int, viewport: Int, margin: Float, max: Int): Int {
    val goal = when {
        start - margin < current -> start - margin
        end + margin > current + viewport -> end + margin - viewport
        else -> return current
    }
    return goal.roundToInt().coerceIn(0, max.coerceAtLeast(0))
}

/**
 * The filter chips at the top of Home in the chosen [style], in one row that scrolls sideways and
 * fades at its ends. [selected] is the position of the chosen chip; [onSelect] receives the
 * position of a tapped one. The tapped chip shows as chosen at once, with no selection
 * animation, so the bar answers in the same frame as the feed below it. A chosen chip that is cut
 * off at an edge slides into view. With [enabled] off the bar is a picture only (the Customize
 * editor's style tiles). Nothing moves at all while the phone saves battery.
 */
@Composable
fun FilterChipBar(
    items: List<FilterChipItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    style: ChipStyle,
    colors: ChipColors,
    modifier: Modifier = Modifier,
    edgePadding: Dp = 16.dp,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // While the phone saves battery the press feedback, the Wrapped chip's light and the slide of
    // a cut-off chip into view are left out too.
    val quiet = remember { PowerMode.heatFloor(context) != ThermalGuard.NONE }
    val bar = remember { ChipBarState() }
    val scroll = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    val target = bar.bounds[selected]
    val toWrapped = items.getOrNull(selected)?.wrapped == true
    // Applied after composition and before drawing, so the marker is drawn on the new chip in
    // the frame that shows the new selection.
    SideEffect {
        if (target != null) bar.moveTo(target, toWrapped)
    }
    LaunchedEffect(target, viewport) {
        val chip = target ?: return@LaunchedEffect
        if (viewport == 0 || !enabled) return@LaunchedEffect
        val pad = with(density) { edgePadding.toPx() }
        val margin = with(density) { FadingEdgeLength.toPx() }
        // The scroll position counts from the first chip, which is on the right in a right-to-left layout.
        val width = viewport + scroll.maxValue
        val start = if (rtl) width - chip.right - pad else chip.left + pad
        val goal = revealScroll(start, start + chip.width, scroll.value, viewport, margin, scroll.maxValue)
        if (goal != scroll.value) {
            if (quiet) scroll.scrollTo(goal) else scroll.animateScrollTo(goal, spring(dampingRatio = 0.9f, stiffness = 380f))
        }
    }
    Box(
        modifier
            .onSizeChanged { viewport = it.width }
            .horizontalFadingEdges(scroll)
            .then(if (enabled) Modifier else Modifier.clearAndSetSemantics { }),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(gapOf(style)),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .horizontalScroll(scroll, enabled = enabled)
                .padding(horizontal = edgePadding, vertical = BarGutter)
                .drawBehind { drawMarker(style, bar, colors, items.size) },
        ) {
            items.forEachIndexed { index, item ->
                val place = Modifier.onPlaced { c ->
                    val p = c.positionInParent()
                    val r = Rect(p.x, p.y, p.x + c.size.width, p.y + c.size.height)
                    if (bar.bounds[index] != r) bar.bounds[index] = r
                }
                val chip = ChipSpec(item, index == selected, index, colors, bar, quiet, enabled) { onSelect(index) }
                when (style) {
                    ChipStyle.CLASSIC -> ClassicChip(chip, place)
                    ChipStyle.GLASS -> GlassChip(chip, place)
                    ChipStyle.SEGMENTED -> SegmentChip(chip, place)
                    ChipStyle.TABS -> TabChip(chip, place)
                    ChipStyle.NEON -> NeonChip(chip, place)
                    ChipStyle.AURORA -> AuroraChip(chip, place)
                    ChipStyle.ICONS -> IconChip(chip, place)
                    ChipStyle.OUTLINE -> OutlineChip(chip, place)
                }
            }
        }
    }
}

/** Space between chips in each style; the Segmented chips share one track. */
private fun gapOf(style: ChipStyle): Dp = when (style) {
    ChipStyle.SEGMENTED -> 0.dp
    ChipStyle.TABS -> 2.dp
    else -> 8.dp
}

/**
 * Everything one chip needs to draw itself. [still] is always true: a change of selection shows at
 * once in every style. [quiet] is true while the phone saves battery, which also leaves out the
 * press feedback and the Wrapped chip's light.
 */
private class ChipSpec(
    val item: FilterChipItem,
    val selected: Boolean,
    val index: Int,
    val colors: ChipColors,
    val bar: ChipBarState,
    val quiet: Boolean,
    val enabled: Boolean,
    val onClick: () -> Unit,
) {
    val still: Boolean get() = true
}

// ---------------------------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------------------------

/** The text style of chip names: the theme's font at 14 sp on a 20 sp line. */
@Composable
private fun labelStyle(weight: FontWeight): TextStyle = LocalTextStyle.current.merge(
    TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = weight, letterSpacing = 0.sp),
)

/**
 * A chip's name, laid out once and drawn while drawing, so colour changes during a selection
 * animation redraw it without recomposing. [paint] draws the laid-out text.
 */
@Composable
private fun ChipLabel(text: String, style: TextStyle, modifier: Modifier = Modifier, paint: DrawScope.(TextLayoutResult) -> Unit) {
    val measurer = rememberTextMeasurer()
    val layout = remember(text, style, measurer) { measurer.measure(text, style, maxLines = 1, softWrap = false) }
    val density = LocalDensity.current
    val width = with(density) { layout.size.width.toDp() }
    val height = with(density) { layout.size.height.toDp() }
    Canvas(modifier.size(width, height)) { paint(layout) }
}

/**
 * Runs [block] each time [key] changes after the chip was first shown, so one-off selection
 * animations play in answer to a tap and not when a chip appears already chosen.
 */
@Composable
private fun OnChange(key: Any?, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        block()
    }
}

/** A 0-to-1 value that follows [on] over [millis] milliseconds, or jumps when [still]. */
@Composable
private fun rememberChoice(on: Boolean, still: Boolean, millis: Int = 200): State<Float> =
    animateFloatAsState(if (on) 1f else 0f, if (still) snap() else tween(millis, easing = FastOutSlowInEasing), label = "chip-choice")

/** A slight shrink while the chip is held down, applied while drawing. */
@Composable
private fun Modifier.pressScale(source: MutableInteractionSource, still: Boolean): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed && !still) 0.94f else 1f,
        spring(dampingRatio = 0.55f, stiffness = 900f),
        label = "chip-press",
    )
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** Makes a chip a tab that can be tapped and reports whether it is chosen; nothing while disabled. */
private fun Modifier.chipClick(spec: ChipSpec, source: MutableInteractionSource, indication: androidx.compose.foundation.Indication? = null): Modifier =
    if (!spec.enabled) this else this
        .clickable(interactionSource = source, indication = indication, role = Role.Tab, onClick = spec.onClick)
        .semantics {
            contentDescription = spec.item.label
            role = Role.Tab
            selected = spec.selected
        }

/** The common size of every chip: at least 32 dp tall, growing with large text. */
private fun Modifier.chipBox(start: Dp, end: Dp = start): Modifier =
    this.heightIn(min = 32.dp).padding(start = start, end = end, top = 6.dp, bottom = 6.dp)

private fun wrappedBrush(left: Float, right: Float, alpha: Float = 1f, deep: Boolean = false): Brush = Brush.horizontalGradient(
    (if (deep) WrappedChipDeep else WrappedChipColors).let { stops -> if (alpha >= 1f) stops else stops.map { it.copy(alpha = it.alpha * alpha) } },
    startX = left,
    endX = right,
)

/** A rounded outline [width] wide drawn just inside the bounds. */
private fun DrawScope.insideOutline(brush: Brush, width: Float, alpha: Float = 1f) {
    drawRoundRect(
        brush = brush,
        topLeft = Offset(width / 2f, width / 2f),
        size = Size(size.width - width, size.height - width),
        cornerRadius = CornerRadius((size.height - width) / 2f),
        style = Stroke(width),
        alpha = alpha,
    )
}

/** Where a centred label sits along its chip, from the chip's box in the bar and the label's width. */
private fun labelLeft(chip: Rect, labelWidth: Float): Float = chip.left + (chip.width - labelWidth) / 2f

private fun labelTop(chip: Rect, labelHeight: Float): Float = chip.top + (chip.height - labelHeight) / 2f

// ---------------------------------------------------------------------------------------------
// Markers drawn behind the chips
// ---------------------------------------------------------------------------------------------

private fun DrawScope.drawMarker(style: ChipStyle, bar: ChipBarState, colors: ChipColors, count: Int) {
    when (style) {
        ChipStyle.GLASS -> if (bar.placed) drawGlassLens(bar, colors)
        ChipStyle.SEGMENTED -> drawSegmentTrack(bar, colors, count)
        ChipStyle.TABS -> drawTabLine(bar, colors, count)
        else -> Unit
    }
}

/** The Glass lens: a frosted pill with a bright rim and a soft coloured glow beneath it. */
private fun DrawScope.drawGlassLens(bar: ChipBarState, colors: ChipColors) {
    val m = bar.marker()
    if (m.width <= 0f) return
    val w = bar.wrapped
    val r = m.height / 2f
    val glow = lerp(colors.accent, WrappedChipColors[0], w)
    val drop = 1.5.dp.toPx()
    for (k in 1..4) {
        val spread = k * 2.dp.toPx()
        drawRoundRect(
            color = glow.copy(alpha = 0.075f * (5 - k) / 4f),
            topLeft = Offset(m.left - spread, m.top - spread + drop),
            size = Size(m.width + spread * 2f, m.height + spread * 2f),
            cornerRadius = CornerRadius(r + spread),
        )
    }
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.10f)), startY = m.top, endY = m.bottom),
        m.topLeft,
        m.size,
        CornerRadius(r),
    )
    drawRoundRect(colors.accent.copy(alpha = 0.2f), m.topLeft, m.size, CornerRadius(r), alpha = 1f - w)
    if (w > 0f) drawRoundRect(wrappedBrush(m.left, m.right), m.topLeft, m.size, CornerRadius(r), alpha = 0.45f * w)
    val line = 1.dp.toPx()
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.6f), Color.White.copy(alpha = 0.06f)), startY = m.top, endY = m.bottom),
        topLeft = Offset(m.left + line / 2f, m.top + line / 2f),
        size = Size(m.width - line, m.height - line),
        cornerRadius = CornerRadius(r - line / 2f),
        style = Stroke(line),
    )
    // A faint light along the top edge, as on curved glass.
    val y = m.top + 2.5.dp.toPx()
    drawLine(
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color.White.copy(alpha = 0.34f), Color.Transparent),
            startX = m.left + r * 0.6f,
            endX = m.right - r * 0.6f,
        ),
        Offset(m.left + r * 0.6f, y),
        Offset(m.right - r * 0.6f, y),
        strokeWidth = 1.dp.toPx(),
        cap = StrokeCap.Round,
    )
}

/** The Segmented track under every chip and the thumb that marks the chosen one. */
private fun DrawScope.drawSegmentTrack(bar: ChipBarState, colors: ChipColors, count: Int) {
    if (count == 0) return
    val first = bar.bounds[0] ?: return
    val last = bar.bounds[count - 1] ?: return
    val pad = 3.dp.toPx()
    val track = Rect(first.left - pad, first.top - pad, last.right + pad, last.bottom + pad)
    val round = CornerRadius(track.height / 2f)
    drawRoundRect(colors.surface, track.topLeft, track.size, round)
    // A shade along the top inner edge gives the track depth.
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.24f), Color.Transparent), startY = track.top, endY = track.top + track.height * 0.5f),
        track.topLeft,
        track.size,
        round,
    )
    if (!bar.placed) return
    val m = bar.marker()
    val r = CornerRadius(m.height / 2f)
    drawRoundRect(Color.Black.copy(alpha = 0.3f), Offset(m.left, m.top + 1.5.dp.toPx()), m.size, r)
    drawRoundRect(colors.accent, m.topLeft, m.size, r)
    val w = bar.wrapped
    if (w > 0f) drawRoundRect(wrappedBrush(m.left, m.right), m.topLeft, m.size, r, alpha = w)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), startY = m.top, endY = m.top + m.height * 0.6f),
        m.topLeft,
        m.size,
        r,
    )
}

/** The Tabs baseline, the line under the chosen name and the light that rises from it. */
private fun DrawScope.drawTabLine(bar: ChipBarState, colors: ChipColors, count: Int) {
    if (count == 0) return
    val first = bar.bounds[0] ?: return
    val last = bar.bounds[count - 1] ?: return
    val hair = 1.dp.toPx()
    drawLine(colors.text.copy(alpha = 0.1f), Offset(first.left, first.bottom - hair / 2f), Offset(last.right, first.bottom - hair / 2f), strokeWidth = hair)
    if (!bar.placed) return
    val m = bar.marker()
    val inset = 10.dp.toPx()
    val left = m.left + inset
    val right = m.right - inset
    if (right <= left) return
    val thick = 3.dp.toPx()
    val w = bar.wrapped
    val tint = lerp(colors.accent, WrappedChipColors[0], w)
    val centre = Offset((left + right) / 2f, m.bottom)
    val half = (right - left) / 2f + inset * 0.6f
    // The glow is a circle squashed into a low ellipse and cut at the line.
    clipRect(top = m.top - BarGutter.toPx(), bottom = m.bottom) {
        withTransform({ scale(1f, (m.height * 0.95f) / half, pivot = centre) }) {
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.32f), Color.Transparent), center = centre, radius = half), radius = half, center = centre)
        }
    }
    drawRoundRect(colors.accent, Offset(left, m.bottom - thick), Size(right - left, thick), CornerRadius(thick / 2f))
    if (w > 0f) drawRoundRect(wrappedBrush(left, right), Offset(left, m.bottom - thick), Size(right - left, thick), CornerRadius(thick / 2f), alpha = w)
}

// ---------------------------------------------------------------------------------------------
// The styles
// ---------------------------------------------------------------------------------------------

/**
 * Classic: solid pills in the interface style's surface; the chosen one takes the accent colour.
 * Wrapped is a dark pill with the gradient outline, filled with the gradient when chosen.
 */
@Composable
private fun ClassicChip(spec: ChipSpec, modifier: Modifier) {
    if (spec.item.wrapped) {
        ClassicWrappedChip(spec, modifier)
        return
    }
    val colors = spec.colors
    val on by rememberChoice(spec.selected, spec.still, 160)
    val source = remember { MutableInteractionSource() }
    val fill = lerp(colors.surface, colors.accent, on)
    val ink = lerp(colors.text, colors.background, on)
    Box(
        contentAlignment = Alignment.Center,
        // The shape is named for the fill as well: glass and outlined chips draw their edge along it.
        modifier = modifier.clip(PillShape).themedBackground(fill, PillShape)
            .chipClick(spec, source, LocalIndication.current)
            .chipBox(14.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.Medium)) { drawText(it, color = ink) }
    }
}

@Composable
private fun ClassicWrappedChip(spec: ChipSpec, modifier: Modifier) {
    val sweep = remember { Animatable(if (wrappedSweepPlayed || spec.quiet || !spec.enabled) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (sweep.value < 1f) sweep.animateTo(1f, tween(1_400, easing = FastOutSlowInEasing))
        if (spec.enabled) wrappedSweepPlayed = true
    }
    val selected = spec.selected
    val source = remember { MutableInteractionSource() }
    val surface = spec.colors.surface
    val deep = spec.colors.light
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(PillShape)
            .drawBehind {
                val brush = wrappedBrush(0f, size.width, deep = deep && !selected)
                if (selected) {
                    drawRoundRect(brush, cornerRadius = CornerRadius(size.height / 2f))
                } else {
                    drawRoundRect(surface, cornerRadius = CornerRadius(size.height / 2f))
                    insideOutline(brush, 1.5.dp.toPx())
                }
                val p = sweep.value
                if (p < 1f) {
                    val x = size.width * (-0.4f + 1.8f * p)
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.45f), Color.Transparent),
                            start = Offset(x - size.height, 0f),
                            end = Offset(x + size.height, size.height),
                        ),
                    )
                }
            }
            .chipClick(spec, source, LocalIndication.current)
            .chipBox(14.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.Bold)) { drawText(it, color = if (selected) WrappedInk else if (deep) spec.colors.text else Color.White) }
    }
}

/**
 * Glass: faint frosted pills with a bright rim. A lens sits behind the chosen chip, and its name
 * is bright exactly where the lens covers it.
 */
@Composable
private fun GlassChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val bar = spec.bar
    val index = spec.index
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val clip = remember { Path() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .drawBehind {
                drawRoundRect(colors.text.copy(alpha = 0.055f), cornerRadius = CornerRadius(size.height / 2f))
                val rim = if (wrapped) wrappedBrush(0f, size.width, 0.8f, deep = colors.light) else Brush.verticalGradient(
                    listOf(colors.text.copy(alpha = 0.2f), colors.text.copy(alpha = 0.04f)),
                )
                insideOutline(rim, 1.dp.toPx())
            }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = colors.text.copy(alpha = 0.74f))
            val chip = bar.bounds[index] ?: return@ChipLabel
            if (!bar.placed) return@ChipLabel
            val lens = bar.marker().translate(-labelLeft(chip, size.width), -labelTop(chip, size.height))
            clip.reset()
            clip.addRoundRect(RoundRect(lens, CornerRadius(lens.height / 2f)))
            clipPath(clip) { drawText(layout, color = if (wrapped && !colors.light) Color.White else colors.text) }
        }
    }
}

/**
 * Segmented: the chips share one track, and a raised thumb marks the chosen one. The names change
 * colour exactly where the thumb covers them.
 */
@Composable
private fun SegmentChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val bar = spec.bar
    val index = spec.index
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val clip = remember { Path() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = colors.text.copy(alpha = 0.72f))
            val chip = bar.bounds[index] ?: return@ChipLabel
            if (!bar.placed) return@ChipLabel
            val thumb = bar.marker().translate(-labelLeft(chip, size.width), -labelTop(chip, size.height))
            clip.reset()
            clip.addRoundRect(RoundRect(thumb, CornerRadius(thumb.height / 2f)))
            val ink = lerp(colors.onAccent, WrappedInk, bar.wrapped)
            clipPath(clip) { drawText(layout, color = ink) }
        }
    }
}

/** Tabs: names only, the chosen one bright, with a glowing line under it. */
@Composable
private fun TabChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val on = rememberChoice(spec.selected, spec.still, 220)
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .chipClick(spec, source)
            .chipBox(12.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            val k = on.value
            if (wrapped) {
                drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light), alpha = 0.72f + 0.28f * k)
            } else {
                drawText(layout, color = lerp(colors.muted, colors.text, k))
            }
        }
    }
}

/**
 * Neon: dark pills with a faint outline. The chosen one is lit like a neon tube, with a bright
 * core line, a bloom around it and a glow on its name.
 */
@Composable
private fun NeonChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val glow = remember { Animatable(if (selected) 1f else 0f) }
    OnChange(selected) {
        when {
            spec.still || !spec.enabled -> glow.snapTo(if (selected) 1f else 0f)
            selected -> glow.animateTo(
                1f,
                keyframes {
                    durationMillis = 440
                    0.85f at 50 using LinearEasing
                    0.18f at 110 using LinearEasing
                    0.95f at 170 using LinearEasing
                    0.5f at 230 using LinearEasing
                    1f at 440 using FastOutSlowInEasing
                },
            )
            else -> glow.animateTo(0f, tween(200))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val tube = if (wrapped) WrappedChipColors[0] else colors.accent
    val core = lerp(tube, Color.White, 0.45f)
    // A tube only looks lit on something dark, so on a light page each chip brings its own plate.
    val plate = Color.Black.copy(alpha = if (colors.light) 0.86f else 0.28f)
    val name = if (colors.light) Color.White.copy(alpha = 0.8f) else colors.muted
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .drawBehind {
                val g = glow.value
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(plate, cornerRadius = r)
                if (g > 0f) drawRoundRect(tube.copy(alpha = 0.1f * g), cornerRadius = r)
                val rest = if (wrapped) wrappedBrush(0f, size.width, 0.55f) else SolidColor(colors.text.copy(alpha = 0.16f))
                insideOutline(rest, 1.dp.toPx(), alpha = 1f - g)
                if (g > 0f) {
                    val tubeBrush = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(tube)
                    for ((width, alpha) in NEON_BLOOM) {
                        drawRoundRect(tubeBrush, cornerRadius = r, style = Stroke(width.toPx()), alpha = alpha * g)
                    }
                    val coreBrush = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(core)
                    insideOutline(coreBrush, 1.5.dp.toPx(), alpha = g)
                }
            }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            val g = glow.value
            val shadow = if (g > 0.01f) Shadow(tube.copy(alpha = 0.9f * g), blurRadius = 10.dp.toPx() * g) else null
            if (wrapped) {
                drawText(layout, brush = wrappedBrush(0f, size.width), alpha = 0.75f + 0.25f * g, shadow = shadow)
            } else {
                drawText(layout, color = lerp(name, lerp(tube, Color.White, if (colors.light) 0.6f else 0.3f), g), shadow = shadow)
            }
        }
    }
}

/** The bloom around a lit Neon chip: stroke widths and their strengths, widest first. */
private val NEON_BLOOM = listOf(11.dp to 0.05f, 7.dp to 0.09f, 4.dp to 0.18f)

/**
 * Aurora: plain pills; the chosen one is filled with a sweep of colours around the accent, with a
 * glossy top and a soft light on its right edge.
 */
@Composable
private fun AuroraChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val sweep = remember { Animatable(if (selected) 1f else 0f) }
    val shown = rememberChoice(selected, spec.still, 180)
    OnChange(selected) {
        if (!selected) return@OnChange
        if (spec.still || !spec.enabled) {
            sweep.snapTo(1f)
        } else {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val stops = remember(colors.accent, colors.highlight, wrapped) { if (wrapped) WrappedChipColors else auroraStops(colors.accent, colors.highlight) }
    val ink = if (wrapped) WrappedInk else if (stops[1].luminance() > 0.3f) colors.background else Color.White
    val bar = spec.bar
    val index = spec.index
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .clip(PillShape)
            .drawBehind {
                drawRect(colors.surface)
                val on = shown.value
                if (wrapped) insideOutline(wrappedBrush(0f, size.width), 1.dp.toPx(), alpha = 1f - on)
                if (on <= 0f) return@drawBehind
                val edge = size.width * sweep.value
                clipRect(right = edge) {
                    drawRect(Brush.linearGradient(stops, start = Offset(0f, size.height), end = Offset(size.width, 0f)), alpha = on)
                    drawRect(
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.Transparent), endY = size.height * 0.6f),
                        alpha = on,
                    )
                }
                if (sweep.value < 1f) {
                    val glowWidth = 14.dp.toPx()
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.4f * on), Color.Transparent),
                            startX = edge - glowWidth,
                            endX = edge + glowWidth * 0.4f,
                        ),
                        topLeft = Offset(edge - glowWidth, 0f),
                        size = Size(glowWidth * 1.4f, size.height),
                    )
                }
            }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            drawText(layout, color = colors.text)
            val on = shown.value
            val chip = bar.bounds[index] ?: return@ChipLabel
            if (on <= 0f) return@ChipLabel
            val edge = chip.width * sweep.value - (chip.width - size.width) / 2f
            if (edge <= 0f) return@ChipLabel
            clipRect(right = edge) { drawText(layout, color = lerp(colors.text, ink, on)) }
        }
    }
}

/** Three colours for the Aurora sweep: the accent and two neighbours on the colour wheel. */
private fun auroraStops(accent: Color, highlight: Color): List<Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent.toArgbInt(), hsv)
    if (hsv[1] < 0.15f) return listOf(accent, lerp(accent, highlight, 0.5f), highlight)
    fun shifted(degrees: Float): Color {
        val out = hsv.copyOf()
        out[0] = (out[0] + degrees + 360f) % 360f
        return Color(android.graphics.Color.HSVToColor(out))
    }
    return listOf(shifted(-28f), accent, shifted(42f))
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255f).roundToInt(),
    (red * 255f).roundToInt(),
    (green * 255f).roundToInt(),
    (blue * 255f).roundToInt(),
)

/**
 * Icons: a small picture beside each name. The chosen chip is filled with the accent colour.
 */
@Composable
private fun IconChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val on = rememberChoice(selected, spec.still, 180)
    val pop = remember { Animatable(1f) }
    OnChange(selected) {
        if (!selected || spec.still || !spec.enabled) return@OnChange
        pop.snapTo(0.55f)
        pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 520f))
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val onFill = if (wrapped) WrappedInk else colors.onAccent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .clip(PillShape)
            .drawBehind {
                drawRect(colors.surface)
                val k = on.value
                if (k > 0f) {
                    if (wrapped) drawRect(wrappedBrush(0f, size.width), alpha = k) else drawRect(colors.accent, alpha = k)
                }
            }
            .chipClick(spec, source)
            .chipBox(start = 11.dp, end = 14.dp),
    ) {
        Canvas(
            Modifier
                .size(16.dp)
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value },
        ) {
            val k = on.value
            if (wrapped && k < 1f) {
                drawGlyph(spec.item.glyph, wrappedBrush(0f, size.width), alpha = 1f - k)
                if (k > 0f) drawGlyph(spec.item.glyph, SolidColor(onFill), alpha = k)
            } else {
                drawGlyph(spec.item.glyph, SolidColor(lerp(colors.text, onFill, k)))
            }
        }
        Spacer(Modifier.width(6.dp))
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            drawText(layout, color = lerp(colors.text, onFill, on.value))
        }
    }
}

/**
 * Outline: thin outlined pills. The chosen one is tinted, its outline takes the accent colour and
 * a tick shows in front of the name.
 */
@Composable
private fun OutlineChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val on = rememberChoice(selected, spec.still, 200)
    val room by animateDpAsState(
        if (selected) 18.dp else 0.dp,
        if (spec.still) snap() else spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "chip-tick-room",
    )
    val tick = remember { Animatable(if (selected) 1f else 0f) }
    OnChange(selected) {
        if (!selected) {
            tick.snapTo(0f)
        } else if (spec.still || !spec.enabled) {
            tick.snapTo(1f)
        } else {
            tick.snapTo(0f)
            tick.animateTo(1f, tween(300, delayMillis = 60, easing = FastOutSlowInEasing))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val bright = if (colors.light) colors.accent else lerp(colors.accent, Color.White, 0.3f)
    val tickPath = remember { Path() }
    val tickPart = remember { Path() }
    val measure = remember { PathMeasure() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .pressScale(source, spec.quiet)
            .drawBehind {
                val k = on.value
                val r = CornerRadius(size.height / 2f)
                if (k > 0f) {
                    if (wrapped) drawRoundRect(wrappedBrush(0f, size.width), cornerRadius = r, alpha = 0.2f * k)
                    else drawRoundRect(colors.accent, cornerRadius = r, alpha = 0.16f * k)
                }
                val width = (1f + 0.5f * k).dp.toPx()
                val line = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(lerp(colors.text.copy(alpha = 0.3f), colors.accent, k))
                insideOutline(line, width)
            }
            .chipClick(spec, source)
            .chipBox(start = 12.dp, end = 14.dp),
    ) {
        Canvas(Modifier.width(room).height(16.dp)) {
            val p = tick.value
            if (p <= 0f) return@Canvas
            val s = 14.dp.toPx()
            val top = (size.height - s) / 2f
            tickPath.reset()
            tickPath.moveTo(s * 0.1f, top + s * 0.55f)
            tickPath.lineTo(s * 0.4f, top + s * 0.82f)
            tickPath.lineTo(s * 0.92f, top + s * 0.22f)
            measure.setPath(tickPath, false)
            tickPart.reset()
            measure.getSegment(0f, measure.length * p, tickPart, true)
            val brush = if (wrapped) wrappedBrush(0f, s, deep = colors.light) else SolidColor(bright)
            drawPath(tickPart, brush, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = lerp(colors.text, bright, on.value))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Glyphs for the Icons style
// ---------------------------------------------------------------------------------------------

/** Draws the picture of [glyph] filling this square: a grid, a note, a microphone, a book or a sparkle. */
internal fun DrawScope.drawGlyph(glyph: ChipGlyph, brush: Brush, alpha: Float = 1f) {
    val s = size.minDimension
    val line = s * 0.11f
    val stroke = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        ChipGlyph.ALL -> {
            val cell = s * 0.4f
            val gap = s * 0.14f
            val start = (s - cell * 2 - gap) / 2f
            for (row in 0..1) for (col in 0..1) {
                drawRoundRect(
                    brush,
                    topLeft = Offset(start + col * (cell + gap), start + row * (cell + gap)),
                    size = Size(cell, cell),
                    cornerRadius = CornerRadius(cell * 0.3f),
                    alpha = alpha,
                )
            }
        }
        ChipGlyph.MUSIC -> {
            val head = Rect(s * 0.12f, s * 0.62f, s * 0.5f, s * 0.92f)
            drawOval(brush, head.topLeft, head.size, alpha = alpha)
            val stemX = head.right - line / 2f
            drawLine(brush, Offset(stemX, head.center.y), Offset(stemX, s * 0.1f), strokeWidth = line, cap = StrokeCap.Round, alpha = alpha)
            val flag = Path().apply {
                moveTo(stemX, s * 0.1f)
                cubicTo(s * 0.62f, s * 0.2f, s * 0.92f, s * 0.26f, s * 0.86f, s * 0.52f)
            }
            drawPath(flag, brush, style = stroke, alpha = alpha)
        }
        ChipGlyph.PODCASTS -> {
            val body = Rect(s * 0.34f, s * 0.06f, s * 0.66f, s * 0.6f)
            drawRoundRect(brush, body.topLeft, body.size, CornerRadius(body.width / 2f), alpha = alpha)
            val cup = Path().apply {
                moveTo(s * 0.18f, s * 0.42f)
                cubicTo(s * 0.18f, s * 0.86f, s * 0.82f, s * 0.86f, s * 0.82f, s * 0.42f)
            }
            drawPath(cup, brush, style = stroke, alpha = alpha)
            drawLine(brush, Offset(s * 0.5f, s * 0.76f), Offset(s * 0.5f, s * 0.94f), strokeWidth = line, cap = StrokeCap.Round, alpha = alpha)
        }
        ChipGlyph.AUDIOBOOKS -> {
            val left = Path().apply {
                moveTo(s * 0.5f, s * 0.26f)
                cubicTo(s * 0.38f, s * 0.16f, s * 0.2f, s * 0.14f, s * 0.08f, s * 0.18f)
                lineTo(s * 0.08f, s * 0.82f)
                cubicTo(s * 0.2f, s * 0.78f, s * 0.38f, s * 0.8f, s * 0.5f, s * 0.9f)
            }
            val right = Path().apply {
                moveTo(s * 0.5f, s * 0.26f)
                cubicTo(s * 0.62f, s * 0.16f, s * 0.8f, s * 0.14f, s * 0.92f, s * 0.18f)
                lineTo(s * 0.92f, s * 0.82f)
                cubicTo(s * 0.8f, s * 0.78f, s * 0.62f, s * 0.8f, s * 0.5f, s * 0.9f)
            }
            drawPath(left, brush, style = stroke, alpha = alpha)
            drawPath(right, brush, style = stroke, alpha = alpha)
            drawLine(brush, Offset(s * 0.5f, s * 0.26f), Offset(s * 0.5f, s * 0.9f), strokeWidth = line * 0.8f, cap = StrokeCap.Round, alpha = alpha)
        }
        ChipGlyph.WRAPPED -> {
            // A four-pointed sparkle with curved sides, and a small one beside it.
            fun sparkle(cx: Float, cy: Float, r: Float) = Path().apply {
                moveTo(cx, cy - r)
                quadraticTo(cx + r * 0.16f, cy - r * 0.16f, cx + r, cy)
                quadraticTo(cx + r * 0.16f, cy + r * 0.16f, cx, cy + r)
                quadraticTo(cx - r * 0.16f, cy + r * 0.16f, cx - r, cy)
                quadraticTo(cx - r * 0.16f, cy - r * 0.16f, cx, cy - r)
                close()
            }
            drawPath(sparkle(s * 0.42f, s * 0.56f, s * 0.42f), brush, alpha = alpha)
            drawPath(sparkle(s * 0.82f, s * 0.2f, s * 0.17f), brush, alpha = alpha)
        }
    }
}

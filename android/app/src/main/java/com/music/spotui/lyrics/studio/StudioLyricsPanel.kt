/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The panel, the swept line, word lift, held-word glow, pause dots, backing
 * vocal reveal and the scroll timing are adapted from BitChord
 * (https://github.com/kushagrasinghx/BitChord, commit 06b6585,
 * sharedUi/.../ui/player/PlayerLyrics.kt, LyricFocus.kt and PlayerQueue.kt),
 * GNU General Public License version 3. See NOTICE.md.
 */

package com.music.spotui.lyrics.studio

import android.graphics.Paint
import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.music.spotui.lyrics.SpicyNativeMotion
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.redrawnAlone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private val LYRIC_EASING = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
private const val LYRIC_SETTLE_MS = 400
/** How long a line takes to fade once the list moves past it with sung lines hidden. */
private const val PAST_FADE_MS = 340
/** How long the list takes to cover the last few pixels after a scroll. */
private const val SETTLE_FIX_MS = 180
private const val STAGGER_STEPS = 3
private const val STAGGER_FRACTION = 0.06f
private const val SCROLL_LEAD_MIN_MS = 350L
private const val SCROLL_LEAD_MAX_MS = 500L
/** Scroll time multipliers for the Gentle, Normal and Quick scroll speeds. */
private val SCROLL_FACTORS = floatArrayOf(1.45f, 1f, 0.62f)
/** Size of lines that are not being sung, for the Off, Subtle and Strong emphasis settings. */
private val INACTIVE_SCALES = floatArrayOf(1f, 0.98f, 0.93f)
/** Glow opacity and radius for the Soft, Normal and Strong glow settings. */
private val GLOW_ALPHAS = floatArrayOf(0.4f, 0.62f, 0.85f)
private val GLOW_RADII = arrayOf(4.dp, 6.dp, 9.dp)
/** Where the line being sung rests, as a fraction of the list height, for each line position. */
private val FOCUS_ANCHORS = floatArrayOf(0f, 0.32f, 0.5f)
private val GLOW_ROOM = 10.dp
/** Space above the line being sung when it rests at the top of a full screen list. */
private val TOP_REST = 34.dp
/** With earlier lines hidden, the top of the list is clear for this height, then fades in. */
private val TOP_CLEAR = 12.dp
private val TOP_CLEAR_FADE = 16.dp
private val WIPE_FEATHER = 30.dp
private val WORD_RISE = 2.dp
private const val GROW_HEADROOM = 3f
private const val GAP_DOTS = 3
private val LINE_FALLOFF_ALPHA = floatArrayOf(1f, 0.74f, 0.6f, 0.48f, 0.4f, 0.34f)
private val LINE_FALLOFF_BLUR = arrayOf(0.dp, 0.45.dp, 0.45.dp, 0.65.dp, 0.85.dp)

/**
 * How a line is drawn for its blur: through a buffer at [scale] times the line's size, blurred with
 * [radius] buffer pixels. A scale of 0 draws the line directly, without a buffer; [ISOLATED] draws
 * it unblurred through a buffer of its own (see [lineBlur]).
 */
internal data class LineBlur(val scale: Float, val radius: Float)
internal val NO_BLUR = LineBlur(0f, 0f)
internal val ISOLATED = LineBlur(-1f, 0f)

/** Below this opacity a line changes no pixel, so it is drawn without a blur buffer. */
private const val VISIBLE_ALPHA = 1f / 255f

/**
 * The softening, as a variance in square pixels, that drawing a line at half resolution and
 * scaling it back up adds by itself: text coverage over two pixels instead of one (4/12 against
 * 1/12) and the bilinear scaling, a tent two pixels wide on each side (4/6).
 */
private const val HALF_SIZE_VARIANCE = 4f / 12f - 1f / 12f + 4f / 6f
private const val BROWSING_ALPHA = 0.8f
private const val PRESSED_SCALE = 0.96f
private const val BACKING_ALPHA = 0.72f
/** Opacity of a line's translation under the line itself. */
private const val TRANSLATION_ALPHA = 0.66f
private const val BACKING_OPEN_MS = 400
private const val BACKING_CLOSE_MS = 450
private const val BACKING_LEAD_MS = 250L
private val BACKING_RISE = 6.dp
private const val BACKING_REST_SCALE = 0.94f
private const val BACKING_FADE_LEAD = 1.6f
private val SKELETON_BLOCKS = listOf(
    floatArrayOf(0.97f, 0.54f),
    floatArrayOf(0.92f, 0.99f, 0.41f),
    floatArrayOf(0.68f),
    floatArrayOf(0.95f, 0.73f),
    floatArrayOf(0.89f, 0.96f, 0.37f),
)

/** Montserrat, as in the rest of the app; used until the lyrics font is provided. */
val StudioFont: FontFamily = com.music.spotui.ui.theme.MontserratSans

/** The font the lyrics screen draws with: the lyrics font that the classic screen also uses. */
val LocalStudioFont = staticCompositionLocalOf { StudioFont }

/** The font of the lyric lines themselves, chosen in the lyrics settings. */
val LocalLyricLineFont = staticCompositionLocalOf { StudioFont }

/** The font family for a font choice from [StudioPrefs.FONT_NAMES]; [lyrics] is the lyrics font. */
fun lyricFontFamily(choice: Int, lyrics: FontFamily): FontFamily = when (choice) {
    StudioPrefs.FONT_APP -> if (com.music.spotui.ui.theme.AppFonts.choice.text == com.music.spotui.ui.theme.AppFonts.DEFAULT) StudioFont else com.music.spotui.ui.theme.AppSans
    StudioPrefs.FONT_SYSTEM -> FontFamily.SansSerif
    StudioPrefs.FONT_SERIF -> FontFamily.Serif
    StudioPrefs.FONT_MONO -> FontFamily.Monospace
    StudioPrefs.FONT_CONDENSED -> CondensedFont
    else -> lyrics
}

/**
 * The name of a font choice on screen. [StudioPrefs.FONT_APP] is drawn in the font the listener
 * chose for the app, so it carries that font's name.
 */
internal fun lyricFontName(choice: Int): String = com.music.spotui.stream.Lang.t(
    if (choice == StudioPrefs.FONT_APP) com.music.spotui.ui.theme.AppFonts.font(com.music.spotui.ui.theme.AppFonts.choice.text).name
    else StudioPrefs.FONT_NAMES.getOrElse(choice) { StudioPrefs.FONT_NAMES[0] },
)

/** The system's condensed sans serif, created once so text layouts can be reused between frames. */
private val CondensedFont: FontFamily by lazy {
    runCatching {
        FontFamily(androidx.compose.ui.text.font.Typeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)))
    }.getOrDefault(FontFamily.SansSerif)
}

/** The side margin of the lyrics and the header for a margin choice. */
internal fun studioGutter(margin: Int, inline: Boolean): Dp = when (margin) {
    0 -> if (inline) 14.dp else 16.dp
    2 -> if (inline) 30.dp else 40.dp
    else -> if (inline) 22.dp else 25.dp
}

/** Loads the lyrics font (regular and bold) from the app's lyrics assets. */
@Composable
fun rememberLyricsFont(): FontFamily {
    val assets = LocalContext.current.assets
    return remember(assets) {
        runCatching {
            FontFamily(
                Font("spicy/LyricsRegular.ttf", assets, FontWeight.Normal),
                Font("spicy/LyricsBold.ttf", assets, FontWeight.Bold),
            )
        }.getOrDefault(StudioFont)
    }
}

/** The default Studio text size in dp, with room for lyrics to wrap on narrow screens. */
@Composable
private fun lyricEmDp(inline: Boolean): Float {
    if (inline) return 22f
    val width = LocalConfiguration.current.screenWidthDp
    return (width * 0.07f).coerceIn(24f, 40f)
}

private class ScrollRun(val id: Int, val delta: Float, val durationMs: Int) {
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

/**
 * How long before a line starts the list begins to move to it: the silence before it, up to a
 * limit that [factor] stretches for a gentler scroll or shortens for a quicker one.
 *
 * When the line being sung has word timing, the list moves only within the silence after it, so
 * its last word is lit before the line moves away (and, with sung lines hidden, fades). Starting
 * a fixed time ahead instead cut off the last word whenever the next line followed closely. A
 * line without word timing is lit as a whole, so the list may move a little ahead of the next one.
 */
internal fun scrollLead(lines: List<StudioLine>, positionMs: Long, factor: Float = 1f): Long {
    val min = (SCROLL_LEAD_MIN_MS * factor).toLong()
    val max = (SCROLL_LEAD_MAX_MS * factor).toLong()
    // Worked out on every drawn frame, so the list is walked without an iterator.
    var current = lines.size - 1
    while (current >= 0 && lines[current].timeMs > positionMs) current--
    if (current < 0) return min
    val line = lines[current]
    val next = lines.getOrNull(current + 1) ?: return min
    val gap = next.timeMs - line.endMs
    return if (line.hasKnownEnd && !line.isGap) gap.coerceIn(0L, max) else gap.coerceIn(min, max)
}

/** How long the move to the line at [index] takes: the silence before it, within the scroll limits. */
internal fun scrollSpan(lines: List<StudioLine>, index: Int, factor: Float = 1f): Int {
    val min = (SCROLL_LEAD_MIN_MS * factor).toLong()
    val max = (SCROLL_LEAD_MAX_MS * factor).toLong()
    val line = lines.getOrNull(index) ?: return min.toInt()
    val previous = lines.getOrNull(index - 1) ?: return min.toInt()
    return (line.timeMs - previous.endMs).coerceIn(min, max).toInt()
}

private fun isRtl(text: String): Boolean {
    var rtl = 0
    var ltr = 0
    for (ch in text) {
        if (ch.code in 0xFB1D..0xFB4F) return true
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
        }
    }
    return rtl > ltr
}

private fun voiceStyle(base: TextStyle, text: String, align: Int, alignEnd: Boolean): TextStyle {
    val rtl = isRtl(text)
    val textAlign = when {
        alignEnd -> if (align == 2) TextAlign.Left else TextAlign.Right
        align == 1 -> TextAlign.Center
        align == 2 -> TextAlign.Right
        rtl -> TextAlign.Right
        else -> TextAlign.Left
    }
    return base.copy(textAlign = textAlign, textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr)
}

private fun originX(align: Int, alignEnd: Boolean): Float = when {
    alignEnd -> if (align == 2) 0f else 1f
    align == 1 -> 0.5f
    align == 2 -> 1f
    else -> 0f
}

/**
 * Fades the top and bottom of the list into the background. As [clearTop] goes from 0 to 1 the
 * top edge changes from a plain fade to a band that is fully clear before it fades in, so lines
 * that have scrolled above the line being sung leave nothing behind at the top.
 *
 * [clearBottom] (read while drawing, in pixels) keeps a band at the bottom free of lines, for
 * controls shown over the list: the bottom fade then ends above that band, with a longer fade, and
 * nothing of the list is drawn below it.
 *
 * The list is recorded once and drawn in three parts. The middle is drawn directly. Each edge is
 * drawn into a buffer only as tall as its fade and masked there, so the renderer keeps two thin
 * buffers instead of one the size of the whole list. A list too short for separate edges is drawn
 * into one buffer with both fades, as before.
 */
internal fun Modifier.fadingEdges(
    clearTop: State<Float>,
    fade: Dp = 28.dp,
    clearBottom: () -> Float = { 0f },
): Modifier = drawWithCache {
    val content = obtainGraphicsLayer()
    val topEdge = obtainGraphicsLayer().apply { compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen }
    val bottomEdge = obtainGraphicsLayer().apply { compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen }
    val px = fade.toPx()
    val controlsFade = CONTROLS_FADE.toPx()
    val clearMax = TOP_CLEAR.toPx()
    val clearFade = TOP_CLEAR_FADE.toPx()
    val width = ceil(size.width).toInt()
    val height = size.height
    onDrawWithContent {
        val amount = clearTop.value
        val clear = clearMax * amount
        val top = px + (clearFade - px) * amount
        val topBrush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = clear, endY = clear + top)
        // Where the list ends: the bottom edge, or the top of the band kept for the controls.
        val band = clearBottom().coerceIn(0f, height)
        val end = height - band
        val bottomFade = if (band > 0f) px + (controlsFade - px) * (band / height * 4f).coerceAtMost(1f) else px
        val bottomBrush = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = end - bottomFade, endY = end)
        content.record { this@onDrawWithContent.drawContent() }
        val topEnd = ceil(clear + top)
        val bottomStart = floor(end - bottomFade)
        if (width <= 0 || topEnd >= bottomStart) {
            topEdge.record {
                drawLayer(content)
                drawRect(topBrush, blendMode = BlendMode.DstIn)
                drawRect(bottomBrush, blendMode = BlendMode.DstIn)
            }
            drawLayer(topEdge)
            return@onDrawWithContent
        }
        clipRect(top = topEnd, bottom = bottomStart) { drawLayer(content) }
        topEdge.record(IntSize(width, topEnd.toInt())) {
            drawLayer(content)
            drawRect(topBrush, blendMode = BlendMode.DstIn)
        }
        drawLayer(topEdge)
        val edgeHeight = ceil(end - bottomStart).toInt()
        if (edgeHeight > 0) {
            bottomEdge.record(IntSize(width, edgeHeight)) {
                translate(top = -bottomStart) { drawLayer(content) }
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = end - bottomFade - bottomStart, endY = end - bottomStart),
                    blendMode = BlendMode.DstIn,
                )
            }
            translate(top = bottomStart) { drawLayer(bottomEdge) }
        }
    }
}

/** The fade above controls drawn over the list (see [fadingEdges]). */
private val CONTROLS_FADE = 56.dp

/**
 * The scrolling lyrics. Follows [clock], keeps the line being sung at the top, the upper third
 * or the centre (always the centre for [centerFocus]), dims and blurs lines by their distance
 * from it, and lets the listener scroll away and come back. A tap on a line asks for a seek to
 * its start and a long press passes the line to [onLineMenu]. The sung part of the line being
 * sung is drawn in [highlight].
 */
@Composable
internal fun StudioLyricsPanel(
    lines: List<StudioLine>,
    trackKey: String,
    clock: LyricsClock,
    isPlaying: Boolean,
    active: Boolean,
    loading: Boolean,
    config: StudioConfig,
    inline: Boolean,
    footer: (@Composable () -> Unit)?,
    onSeekToLine: (Long) -> Unit,
    modifier: Modifier = Modifier,
    centerFocus: Boolean = false,
    highlight: Color = Color.White,
    onLineMenu: ((StudioLine) -> Unit)? = null,
    restoreTop: Double? = null,
    restored: () -> Unit = {},
    restoreRow: IntArray? = null,
    saveScroll: (String, Int, Int, Double, Boolean) -> Unit = { _, _, _, _, _ -> },
    clearBottom: () -> Float = { 0f },
) {
    val panelPlaying = isPlaying && active
    val isSynced = remember(lines) { lines.any { it.timeMs > 0L } }
    val scrollFactor = SCROLL_FACTORS[config.scrollSpeed.coerceIn(0, SCROLL_FACTORS.lastIndex)]
    // The rows read this stand-in for the clock instead of the clock itself. It changes only
    // when the song reaches a time at which a row can look different, so the per-row states
    // below are worked out a few times a second instead of on every frame.
    val boundaries = remember(lines) {
        lyricTimeBoundaries(lines, BACKING_LEAD_MS, SpicyNativeMotion.PAUSE_DOTS_HIDE_BEFORE_VOCALS_MS)
    }
    val times = rememberClockValue(clock, boundaries) { boundaryFloor(boundaries, it) }
    val activeRows by remember(lines, isSynced, times) {
        derivedStateOf { if (!isSynced) emptyList() else activeLyricRows(lines, times.longValue) }
    }
    val scrollLine = activeRows.firstOrNull() ?: -1
    val leadLine = rememberClockValue(clock, lines, isSynced, scrollFactor) { now ->
        if (isSynced) firstActiveRow(lines, now + scrollLead(lines, now, scrollFactor)).toLong() else -1L
    }.longValue.toInt()
    val focusLine = if (leadLine >= 0) leadLine else scrollLine
    val listState = rememberLazyListState()
    val viewportHeight by remember(listState) { derivedStateOf { listState.layoutInfo.viewportSize.height } }
    var browsing by remember(trackKey) { mutableStateOf(false) }
    // True while a finger rests on the lyrics. The list then waits to move to the next line, so a
    // line being held for its menu stays under the finger instead of scrolling away mid-press.
    var touching by remember { mutableStateOf(false) }
    val glowing = config.glow && !config.lightEffects && Build.VERSION.SDK_INT >= 31
    val blurring = config.blur && !config.lightEffects && Build.VERSION.SDK_INT >= 31
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) browsing = true }
    }
    val currentLine by rememberUpdatedState(focusLine)
    val activeOnScreen by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.index == currentLine } }
    }
    LaunchedEffect(browsing, activeOnScreen, listState.isScrollInProgress, panelPlaying) {
        if (panelPlaying && browsing && activeOnScreen && !listState.isScrollInProgress) {
            delay(600)
            browsing = false
        }
    }
    val resumeMs = config.resumeSeconds * 1_000L
    LaunchedEffect(browsing, listState.isScrollInProgress, panelPlaying, resumeMs) {
        if (panelPlaying && browsing && !listState.isScrollInProgress) {
            delay(resumeMs)
            browsing = false
        }
    }
    var run by remember(lines) { mutableStateOf(ScrollRun(0, 0f, LYRIC_SETTLE_MS)) }
    val since = remember(lines) { mutableFloatStateOf(0f) }
    LaunchedEffect(run.id) {
        if (run.id == 0) return@LaunchedEffect
        animate(0f, run.spanMs, animationSpec = tween(run.spanMs.toInt(), easing = LinearEasing)) { value, _ -> since.floatValue = value }
    }
    var placed by remember(trackKey) { mutableStateOf(false) }
    LaunchedEffect(restoreTop, trackKey, lines, active) {
        if (restoreTop != null && active && lines.isNotEmpty()) {
            browsing = true
            snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            if (restoreRow != null && restoreRow[0] in lines.indices) {
                listState.scrollToItem(restoreRow[0], restoreRow[1])
            } else {
                listState.scrollToItem(0)
                listState.scrollBy(restoreTop.toFloat())
            }
            placed = true
            restored()
        }
    }
    LaunchedEffect(trackKey, browsing, listState.isScrollInProgress, restoreTop) {
        if (restoreTop == null && !listState.isScrollInProgress && lines.isNotEmpty()) {
            val info = listState.layoutInfo
            val avg = info.visibleItemsInfo.map { it.size }.average().takeIf { it.isFinite() } ?: 0.0
            saveScroll(trackKey, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, listState.firstVisibleItemIndex * avg + listState.firstVisibleItemScrollOffset, browsing)
        }
    }
    // Where the line being sung rests, as a fraction of the list height; 0 is just under the top.
    val anchor = if (!isSynced) 0f else if (centerFocus) 0.5f else FOCUS_ANCHORS[config.position.coerceIn(0, FOCUS_ANCHORS.lastIndex)]
    val anchored = anchor > 0f
    val focusOffset: (Int) -> Int = { size ->
        if (!anchored) 0 else {
            val info = listState.layoutInfo
            (info.viewportStartOffset + (info.viewportEndOffset - info.viewportStartOffset) * anchor - size / 2f).roundToInt()
        }
    }
    LaunchedEffect(focusLine, browsing, touching, active, lines, anchor) {
        if (restoreTop == null && active && isSynced && !browsing && !touching && focusLine >= 0 && focusLine in lines.indices) {
            snapshotFlow { listState.layoutInfo }.first { it.viewportSize.height > 0 && (!anchored || it.beforeContentPadding > 0) }
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
            when {
                !placed || !config.smooth -> {
                    listState.scrollToItem(focusLine, scrollOffset = -focusOffset(0))
                    if (anchored) {
                        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                            ?.let { listState.scrollBy((it.offset - focusOffset(it.size)).toFloat()) }
                    }
                    placed = true
                }
                visible != null -> {
                    val span = scrollSpan(lines, focusLine, scrollFactor)
                    val distance = (visible.offset - focusOffset(visible.size)).toFloat()
                    run = ScrollRun(run.id + 1, distance, span)
                    listState.animateScrollBy(distance, tween(durationMillis = span, easing = LYRIC_EASING))
                    // Rows above can change height while the list moves, for example the pause
                    // dots folding away, so the distance measured at the start can be off by that
                    // much. The rest is covered here, which also leaves the line exactly at the
                    // start of the content, where the list keeps it in place from then on.
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }?.let {
                        val rest = (it.offset - focusOffset(it.size)).toFloat()
                        if (abs(rest) >= 1f) listState.animateScrollBy(rest, tween(SETTLE_FIX_MS, easing = FastOutSlowInEasing))
                    }
                }
                else -> listState.animateScrollToItem(focusLine, scrollOffset = -focusOffset(0))
            }
        }
    }
    // Lines already sung fade out completely when the listener chose to hide them; at the top
    // position the top edge is also kept clear, so a line that has scrolled up out of view does
    // not show through the edge fade under the header.
    val hidePast = isSynced && config.past == StudioPrefs.PAST_HIDE
    val clearTop = animateFloatAsState(
        targetValue = if (hidePast && !anchored && !browsing && !inline) 1f else 0f,
        animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyricClearTop",
    )
    if (lines.isEmpty()) {
        if (loading) StudioSkeleton(modifier.padding(horizontal = 24.dp))
        return
    }
    val density = LocalDensity.current
    val font = LocalLyricLineFont.current
    val em = lyricEmDp(inline) * StudioPrefs.STUDIO_SCALE * config.sizePercent / 100f
    val emSp = with(density) { em.dp.toSp() }
    val backingSp = with(density) { (em * 0.6f).dp.toSp() }
    val translationSp = with(density) { (em * 0.5f).dp.toSp() }
    val gapEms = when (config.spacing) {
        0 -> 0.3f
        2 -> 0.9f
        else -> 0.55f
    }
    val lineGap = (em * gapEms).dp - GLOW_ROOM * 2
    val dimFactor = when (config.dim) {
        0 -> 0.7f
        2 -> 1.25f
        else -> 1f
    }
    val gutter = studioGutter(config.margin, inline)
    val inactiveScale = INACTIVE_SCALES[config.emphasis.coerceIn(0, INACTIVE_SCALES.lastIndex)]
    val glowTarget = GLOW_ALPHAS[config.glowStrength.coerceIn(0, GLOW_ALPHAS.lastIndex)]
    val glowRadius = GLOW_RADII[config.glowStrength.coerceIn(0, GLOW_RADII.lastIndex)]
    val unsungAlpha = StudioPrefs.UNSUNG_ALPHA[config.unsung.coerceIn(0, StudioPrefs.UNSUNG_ALPHA.lastIndex)]
    // A line blurred at least this much is drawn into a half size buffer (see [lineBlur]): the
    // smallest blur step whose softness the half size drawing can still match.
    val halfFromPx = remember(density) {
        LINE_FALLOFF_BLUR.map { with(density) { it.toPx() } }.firstOrNull { halfSizeBlurRadius(it) > 0f } ?: Float.MAX_VALUE
    }
    val splitDuets = config.duet == StudioPrefs.DUET_SPLIT
    val tapSeek = isSynced && config.tapSeek
    val menu = onLineMenu?.takeIf { config.lineMenu }
    val haptics = LocalHapticFeedback.current
    val letterSpacing = when (config.tracking) {
        0 -> (-0.025f).em
        2 -> 0.06f.em
        else -> TextUnit.Unspecified
    }
    val shadow = if (!config.shadow) null else with(density) {
        Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2.dp.toPx()), 10.dp.toPx())
    }
    val baseStyle = remember(font, emSp, config.bold, letterSpacing, shadow) {
        TextStyle(
            fontFamily = font,
            fontSize = emSp,
            lineHeight = emSp * 1.181818f,
            fontWeight = if (config.bold) FontWeight.Bold else FontWeight.Normal,
            letterSpacing = letterSpacing,
            shadow = shadow,
        )
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fadingEdges(clearTop, clearBottom = clearBottom).noticeHold { touching = it },
        contentPadding = PaddingValues(
            top = if (anchored) with(density) { viewportHeight.toDp() } * anchor else (if (inline) 12.dp else TOP_REST) - GLOW_ROOM,
            bottom = with(density) { viewportHeight.toDp() } * 0.7f,
            start = gutter - GLOW_ROOM,
            end = gutter - GLOW_ROOM,
        ),
        // Each line is padded by the glow room on every side, so the list gap is the wanted gap
        // less twice that room. A negative gap only overlaps that transparent padding.
        verticalArrangement = Arrangement.spacedBy(lineGap),
        // The small card in Now Playing follows the song but does not scroll by touch, so a drag
        // over it scrolls Now Playing; the lines scroll by touch only in full screen.
        userScrollEnabled = !inline,
    ) {
        itemsIndexed(lines) { index, line ->
            if (!isSynced && line.isGap) {
                Spacer(Modifier.height(14.dp))
                return@itemsIndexed
            }
            val alignEnd = line.alignEnd && splitDuets
            if (line.isGap) {
                GapRow(line, clock, times, em, config.align, alignEnd, glowing, highlight)
                return@itemsIndexed
            }
            val offset = if (scrollLine < 0) 0 else index - scrollLine
            val distance = abs(offset)
            val isActive = isSynced && index in activeRows
            val sung = offset < 0
            val step = distance.coerceAtMost(LINE_FALLOFF_ALPHA.lastIndex)
            // Read only inside the line's layer, so a change of the blur redraws the line
            // without composing it again.
            val blur = animateDpAsState(
                targetValue = if (!isSynced || !blurring || browsing || isActive) 0.dp
                else LINE_FALLOFF_BLUR[step.coerceAtMost(LINE_FALLOFF_BLUR.lastIndex)],
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricBlur",
            )
            // With sung lines hidden, a line starts to fade once the list moves past it and its own
            // words have been sung (a backing vocal may still sound). It is then gone before it
            // reaches the top edge, so no descenders show through the edge fade at any size. A
            // line whose last word overlaps the start of the next one waits for that word.
            val wordsEnd = line.words.lastOrNull()?.endMs ?: line.sungUntilMs
            val wordsDone by remember(line, wordsEnd, times) {
                derivedStateOf { wordsEnd == null || times.longValue >= wordsEnd }
            }
            val leaving = hidePast && !browsing && (sung || (focusLine >= 0 && index < focusLine && wordsDone))
            val lineAlpha by animateFloatAsState(
                targetValue = when {
                    !isSynced -> 0.95f
                    leaving -> 0f
                    isActive -> 1f
                    browsing -> BROWSING_ALPHA
                    else -> (LINE_FALLOFF_ALPHA[step] * dimFactor).coerceAtMost(0.95f)
                },
                animationSpec = if (leaving) tween(PAST_FADE_MS, easing = FastOutSlowInEasing)
                else tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricAlpha",
            )
            val style = voiceStyle(baseStyle, line.text, config.align, alignEnd)
            val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
            val staggerDelay = behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val lineScale by animateFloatAsState(
                targetValue = when {
                    pressed -> PRESSED_SCALE
                    isActive || !isSynced -> 1f
                    else -> inactiveScale
                },
                animationSpec = tween(if (pressed) 120 else LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricScale",
            )
            // The glow and the lit colour are read only while drawing, so their changes redraw the
            // line without composing it again.
            val glow = animateFloatAsState(
                targetValue = if (isActive && glowing) glowTarget else 0f,
                animationSpec = tween(420),
                label = "lyricGlow",
            )
            // The sung part takes the highlight colour while the line is sung, then turns white.
            val lit = animateColorAsState(
                targetValue = if (isActive) highlight else Color.White,
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricLit",
            )
            // The buffer a blurred line is drawn through. It is used only while the line is
            // blurred and visible; a line that has faded out completely changes no pixel, so it
            // is drawn without one.
            val blurBuffer = remember { if (Build.VERSION.SDK_INT >= 31) BlurBuffer() else null }
            val ownLayer = rememberGraphicsLayer().apply {
                compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            }
            // The lit copy of a word-timed line replaces the dim copy beneath it ([sweepText]).
            // Drawn straight onto the screen at an opacity below 1, it would also replace the
            // background under its letters, so such a line is drawn through a buffer of its own
            // while it shows a lit part: when its opacity is below 1, or when it has a backing
            // vocal, which is drawn at a lower opacity. A blurred line already has its blur buffer.
            val replacesFrom = remember(line, config.backing) { replacingFrom(line, config.backing) }
            // Keyed by everything the mode reads, because list items are reused by position across songs.
            val hasBacking = line.background != null
            val blurMode = remember(blur, halfFromPx, density, replacesFrom, times, hasBacking) {
                derivedStateOf(structuralEqualityPolicy()) {
                    lineBlurMode(with(density) { blur.value.toPx() }, lineAlpha, times.longValue, replacesFrom, hasBacking, halfFromPx)
                }
            }
            val origin = originX(config.align, alignEnd)
            val shape = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    // A line drawn through its own unblurred buffer is scaled inside that buffer
                    // ([lineBlur]), so its letters are drawn at their final size, not resampled.
                    val drawnScale = if (blurMode.value == ISOLATED) 1f else lineScale
                    scaleX = drawnScale
                    scaleY = drawnScale
                    transformOrigin = TransformOrigin(origin, 0.5f)
                    alpha = lineAlpha
                    translationY = if (staggerDelay <= 0f) 0f else {
                        val elapsed = since.floatValue
                        run.delta * (
                            LYRIC_EASING.transform((elapsed / run.durationMs).coerceIn(0f, 1f)) -
                                LYRIC_EASING.transform(((elapsed - staggerDelay) / run.durationMs).coerceIn(0f, 1f))
                            )
                    }
                    // A dimmed line used to be drawn into a buffer of its own for its opacity, and
                    // a blurred line into a second one for the blur; the renderer keeps such
                    // buffers for as long as the line is shown. A line now applies its opacity to
                    // each thing it draws (the lit copy replaces the dim copy beneath it, see
                    // [SweptLyricLine]). A blurred line draws one thing, its blur buffer, so the
                    // opacity applies to the blurred line as a whole. The blur is set here, with
                    // the other layer properties, so a change of radius does not record the line
                    // again.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    val lineBlur = blurMode.value
                    if (Build.VERSION.SDK_INT >= 31 && lineBlur.scale > 0f) blurBuffer?.blur(lineBlur.radius)
                }
                .lineBlur(blurBuffer, ownLayer, blurMode, { lineScale }, origin)
                // The padding around the text keeps the glow and the risen letters within the bounds.
                .redrawnAlone()
                .combinedClickable(
                    enabled = tapSeek || menu != null,
                    interactionSource = interaction,
                    indication = null,
                    onLongClick = menu?.let { open ->
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            open(line)
                        }
                    },
                    onClick = { if (tapSeek) onSeekToLine(line.timeMs) },
                )
            val backingOpen = line.background?.takeIf { config.backing }?.let { backing ->
                val due by remember(backing, times) {
                    derivedStateOf {
                        val now = times.longValue
                        now >= backing.timeMs - BACKING_LEAD_MS && now < backing.endMs
                    }
                }
                // A backing vocal stays open once the list has moved past its line. Folding it
                // away above the line being sung would pull that line up into the top edge.
                val passed = focusLine >= 0 && index < focusLine
                val wanted = !isSynced || passed || if (backing.isWordSynced) due else (isActive || index == focusLine)
                animateFloatAsState(
                    targetValue = if (wanted) 1f else 0f,
                    animationSpec = if (wanted) tween(BACKING_OPEN_MS, easing = LYRIC_EASING)
                    else tween(BACKING_CLOSE_MS, delayMillis = if (index < focusLine) run.durationMs else 0, easing = FastOutSlowInEasing),
                    label = "backingOpen",
                )
            }
            Column(modifier = shape) {
                Voice(
                    line = line, clock = clock, times = times, style = style,
                    isActive = isActive, sung = sung, synced = isSynced, browsing = browsing,
                    glow = glow, room = GLOW_ROOM, rise = config.lift && !config.lightEffects,
                    feather = !config.lightEffects && config.sweep == StudioPrefs.SWEEP_SMOOTH,
                    lit = lit, unsungAlpha = unsungAlpha, sweepMode = config.sweep, glowRadius = glowRadius,
                    modifier = Modifier.fillMaxWidth(),
                )
                val translated = line.translation
                if (translated != null) {
                    Text(
                        text = Lang.name(translated),
                        style = voiceStyle(
                            baseStyle.copy(fontSize = translationSp, lineHeight = translationSp * 1.3f, fontWeight = FontWeight.Medium),
                            translated, config.align, alignEnd,
                        ),
                        color = Color.White.copy(alpha = if (!isSynced || isActive) TRANSLATION_ALPHA else TRANSLATION_ALPHA * 0.8f),
                        modifier = Modifier.fillMaxWidth().padding(start = GLOW_ROOM, end = GLOW_ROOM, bottom = GLOW_ROOM * 0.5f)
                            .semantics { contentDescription = Lang.format("Translation: {}", translated) },
                    )
                }
                val backing = line.background
                if (backing != null && backingOpen != null) {
                    val shown = remember(backing) { backing.withoutBrackets() }
                    Column(Modifier.fillMaxWidth().revealBacking(backingOpen, origin)) {
                        Voice(
                            line = shown, clock = clock, times = times,
                            style = voiceStyle(
                                baseStyle.copy(fontSize = backingSp, lineHeight = backingSp * 1.25f),
                                backing.text,
                                config.align,
                                alignEnd,
                            ),
                            isActive = isActive, sung = sung, synced = isSynced, browsing = browsing,
                            glow = null, room = 0.dp, rise = false,
                            feather = !config.lightEffects && config.sweep == StudioPrefs.SWEEP_SMOOTH,
                            lit = lit, unsungAlpha = unsungAlpha, sweepMode = config.sweep, glowRadius = glowRadius,
                            modifier = Modifier.fillMaxWidth()
                                .padding(start = GLOW_ROOM, end = GLOW_ROOM, bottom = GLOW_ROOM)
                                .graphicsLayer {
                                    alpha = BACKING_ALPHA
                                    compositingStrategy = CompositingStrategy.ModulateAlpha
                                },
                        )
                    }
                }
            }
        }
        if (footer != null) item { Box(Modifier.padding(GLOW_ROOM)) { footer() } }
    }
}

/**
 * How a line is drawn for its blur ([LineBlur]) from everything that decides it: the blur in
 * pixels, the line's opacity, the lyrics clock, the time from which the line draws a lit copy over
 * its dim copy ([replacingFrom]), whether it shows a backing vocal, and the blur from which a half
 * size buffer is used. The `remember` that holds the result is keyed by the same inputs.
 */
internal fun lineBlurMode(px: Float, lineAlpha: Float, time: Long, replacesFrom: Long, hasBacking: Boolean, halfFromPx: Float): LineBlur = when {
    lineAlpha < VISIBLE_ALPHA -> NO_BLUR
    px <= 0f -> if (time >= replacesFrom && (lineAlpha < 1f || hasBacking)) ISOLATED else NO_BLUR
    px >= halfFromPx -> LineBlur(0.5f, halfSizeBlurRadius(px))
    else -> LineBlur(1f, px)
}

/**
 * Draws a blurred line through [buffer], which carries the blur. A line drawn through a reduced
 * buffer (a [LineBlur] scale below 1) is recorded at that fraction of its width and height and
 * scaled back up when drawn, so its buffer and the blurred copy the renderer keeps of it take
 * less memory; the reduced radius set for it ([halfSizeBlurRadius]) keeps the softness of the
 * full size blur. An [ISOLATED] line is recorded unblurred at full size into [layer], which is
 * then a buffer of its own, with the line's [lineScale] about [originX] applied inside it.
 */
private fun Modifier.lineBlur(
    buffer: BlurBuffer?, layer: GraphicsLayer, mode: State<LineBlur>, lineScale: () -> Float, originX: Float,
): Modifier = drawWithContent {
    val blur = mode.value
    when {
        blur == ISOLATED -> {
            val s = lineScale()
            layer.record {
                scale(s, s, pivot = Offset(size.width * originX, size.height / 2f)) { this@drawWithContent.drawContent() }
            }
            drawLayer(layer)
        }
        Build.VERSION.SDK_INT >= 31 && buffer != null && blur.scale > 0f && drawContext.canvas.nativeCanvas.isHardwareAccelerated ->
            buffer.draw(this, blur.scale)
        else -> drawContent()
    }
}

/**
 * The buffer of a blurred line. Android leaves it out wherever the line lies outside the area that is
 * drawn, which it does not do for a [GraphicsLayer]. It keeps the blurred picture for one such area
 * only: when the top edge of the list was drawn again for the line being sung, it blurred every line
 * below for that edge, where none of them shows, and once more for the list itself.
 */
@RequiresApi(31)
private class BlurBuffer {
    private val node = RenderNode("lyricBlur")
    private var radius = -1f

    /** Sets the blur to [radius] in pixels of the buffer. The line is not recorded again for it. */
    fun blur(radius: Float) {
        if (radius == this.radius) return
        this.radius = radius
        node.setRenderEffect(BlurEffect(radius, radius, TileMode.Decal).asAndroidRenderEffect())
    }

    /** Records the content of [line] at [scale] and draws it blurred at its full size. */
    fun draw(line: ContentDrawScope, scale: Float) = with(line) {
        node.setPosition(0, 0, ceil(size.width * scale).toInt(), ceil(size.height * scale).toInt())
        val shown = drawContext.canvas
        drawContext.canvas = Canvas(node.beginRecording())
        try {
            scale(scale, scale, pivot = Offset.Zero) { line.drawContent() }
        } finally {
            node.endRecording()
            drawContext.canvas = shown
        }
        scale(1f / scale, 1f / scale, pivot = Offset.Zero) { drawContext.canvas.nativeCanvas.drawRenderNode(node) }
    }
}

/**
 * The time from which [line] draws a lit copy over its dim copy (see [sweepText]): the start of its
 * own animation or of its shown backing vocal's, whichever is first, for word-timed text only.
 * [Long.MAX_VALUE] when it never does.
 */
private fun replacingFrom(line: StudioLine, backing: Boolean): Long {
    val own = if (line.isWordSynced) line.animatesFromMs else Long.MAX_VALUE
    val back = line.background?.takeIf { backing && it.isWordSynced }?.animatesFromMs ?: Long.MAX_VALUE
    return minOf(own, back)
}

/**
 * The blur radius, in half resolution pixels, that gives a line drawn at half size and scaled back
 * up the softness of a blur of [fullRadiusPx] at full size, or 0 when the half size drawing
 * cannot match it (it is already as soft). The renderer turns a radius r into a Gaussian with a
 * standard deviation of 0.57735 r + 0.5 pixels, and the variances of successive softenings add.
 */
internal fun halfSizeBlurRadius(fullRadiusPx: Float): Float {
    if (fullRadiusPx <= 0f) return 0f
    val sigma = 0.57735f * fullRadiusPx + 0.5f
    val rest = sigma * sigma - HALF_SIZE_VARIANCE
    val halfSigma = if (rest > 0f) sqrt(rest) / 2f else 0f
    return if (halfSigma <= 0.5f) 0f else (halfSigma - 0.5f) / 0.57735f
}

@Composable
private fun GapRow(
    line: StudioLine,
    clock: LyricsClock,
    times: LongState,
    em: Float,
    align: Int,
    alignEnd: Boolean,
    glowing: Boolean,
    highlight: Color,
) {
    val inBreak by remember(line, times) {
        derivedStateOf { times.longValue in line.timeMs until line.endMs }
    }
    val visible by remember(line, times) {
        derivedStateOf {
            val now = times.longValue
            now >= line.timeMs && now < line.endMs - SpicyNativeMotion.PAUSE_DOTS_HIDE_BEFORE_VOCALS_MS
        }
    }
    val reveal by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(240, easing = LYRIC_EASING),
        label = "pauseDotsVisibility",
    )
    if (!inBreak || reveal == 0f) return
    val drawnAt = rememberClockValue(clock, line) { it.coerceIn(line.timeMs, line.endMs) }
    val dot = remember { SpicyNativeMotion.PauseDot() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val radius = (em * 0.13f).dp
    val spacing = (em * 0.45f).dp
    val width = radius * (GAP_DOTS * 2) + spacing * (GAP_DOTS - 1)
    val dotDuration = (line.endMs - line.timeMs - SpicyNativeMotion.PAUSE_DOTS_SETTLE_BEFORE_VOCALS_MS) / GAP_DOTS.toDouble()
    val horizontal = when {
        align == 1 && !alignEnd -> Alignment.Center
        (align == 2) != alignEnd -> Alignment.CenterEnd
        else -> Alignment.CenterStart
    }
    val tint = highlight.toArgb() and 0xFFFFFF
    Box(
        contentAlignment = horizontal,
        modifier = Modifier.fillMaxWidth().height((em * 1.3f * reveal).dp)
            .graphicsLayer { alpha = reveal }
            .redrawnAlone()
            .semantics { contentDescription = Lang.t("Instrumental interlude") },
    ) {
        Box(
            Modifier.padding(horizontal = GLOW_ROOM).size(width, (em * 1.3f).dp).drawBehind {
                val phase = (drawnAt.longValue - line.timeMs) / dotDuration
                val radiusPx = radius.toPx()
                val stride = radiusPx * 2f + spacing.toPx()
                drawIntoCanvas { canvas ->
                    repeat(GAP_DOTS) { index ->
                        dot.update((phase - index).coerceIn(0.0, 1.0))
                        paint.color = ((dot.opacity * 255f).roundToInt() shl 24) or tint
                        val glow = dot.glow.toFloat().coerceIn(0f, 1f)
                        if (glowing && glow > 0.05f) {
                            val shadowAlpha = (glow * 230f).roundToInt()
                            paint.setShadowLayer((4f + glow * 6f).dp.toPx(), 0f, 0f, (shadowAlpha shl 24) or tint)
                        } else {
                            paint.clearShadowLayer()
                        }
                        canvas.nativeCanvas.drawCircle(
                            radiusPx + index * stride,
                            size.height / 2f + (dot.y.toFloat() * em).dp.toPx(),
                            radiusPx * dot.scale.toFloat(),
                            paint,
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun Voice(
    line: StudioLine,
    clock: LyricsClock,
    times: LongState,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    browsing: Boolean,
    glow: State<Float>?,
    room: Dp,
    rise: Boolean,
    feather: Boolean,
    lit: State<Color>,
    unsungAlpha: Float,
    sweepMode: Int,
    glowRadius: Dp,
    modifier: Modifier = Modifier,
) {
    if (line.isWordSynced) {
        val tail = animateFloatAsState(if (sung) 1f else unsungAlpha, label = "lyricTail")
        SweptLyricLine(
            line = line, clock = clock, times = times, style = style, dimAlpha = tail, modifier = modifier,
            glow = glow.takeUnless { browsing }, glowRoom = room, feather = feather && isActive, rise = rise,
            lit = lit, sweepMode = sweepMode, glowRadius = glowRadius,
        )
    } else {
        val bright = animateFloatAsState(if (!synced || sung || isActive) 1f else unsungAlpha, label = "lyricLit")
        BasicText(text = Lang.name(line.text), style = style, color = { lit.value.copy(alpha = bright.value) }, modifier = modifier.padding(room))
    }
}

/**
 * A lyric line with the sung part lit and the boundary moving across the words with the voice.
 * A dim copy and a lit copy of the same text are stacked; the lit copy is drawn over what has
 * been sung, with a soft edge ahead of the boundary. A third, blurred copy between them glows
 * only on words held long enough, letter by letter.
 *
 * Only the dim copy is laid out as text; the lit copy is drawn from the same layout. The lit
 * copy replaces the dim pixels beneath it (see [sweepText]), so the line can apply its opacity to
 * each thing it draws instead of drawing into a buffer of its own first, with the same result.
 * This needs the pixels around the line to be transparent whenever that opacity is below 1; the
 * list draws such a line through a buffer of its own or its blur buffer (see [lineBlur]).
 */
@Composable
private fun SweptLyricLine(
    line: StudioLine,
    clock: LyricsClock,
    times: LongState,
    style: TextStyle,
    dimAlpha: State<Float>,
    glow: State<Float>?,
    glowRoom: Dp,
    feather: Boolean,
    rise: Boolean,
    lit: State<Color>,
    sweepMode: Int,
    glowRadius: Dp,
    modifier: Modifier = Modifier,
) {
    // The shadow belongs under the dim copy only; the lit and glow copies are drawn over it.
    val plain = remember(style) { if (style.shadow == null) style else style.copy(shadow = Shadow.None) }
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val growth = remember { CharGrowth() }
    val edge = remember { SweepEdge() }
    // Changes on every frame while the line moves and not at all before and after that.
    val drawnAt = rememberClockValue(clock, line) { line.drawnTime(it) }
    // The glow copy draws something only while a held word grows; it is composed only then, so
    // the buffers it needs exist only for that time.
    val glows = if (glow == null || line.growingWords.isEmpty()) false else {
        val now by remember(line, times, glow) { derivedStateOf { line.isGrowing(times.longValue) && glow.value > 0.01f } }
        now
    }
    val room = if (glowRoom > 0.dp) Modifier.padding(glowRoom) else Modifier
    val riseAgainst: (Modifier) -> Modifier = { inner ->
        if (!rise) inner else Modifier.drawWithContent {
            val measured = layout
            if (measured == null || line.words.isEmpty()) drawContent()
            else riseWith(measured, line, drawnAt.longValue, glowRoom.toPx(), WORD_RISE.toPx(), growth) { this@drawWithContent.drawContent() }
        }.then(inner)
    }
    Box(modifier) {
        // Each copy takes the full width, so a single-line text is placed by its alignment
        // (centre, right or duet side) instead of at the start of the row.
        BasicText(
            text = Lang.name(line.text), style = style, color = { Color.White.copy(alpha = dimAlpha.value) },
            onTextLayout = { layout = it }, modifier = Modifier.fillMaxWidth().then(riseAgainst(room)),
        )
        if (glow != null && glows) {
            BasicText(
                text = Lang.name(line.text), style = plain, color = { lit.value },
                modifier = Modifier
                    .fillMaxWidth()
                    // Opacity and blur share one buffer; both apply to the blurred copy as a whole.
                    .graphicsLayer {
                        alpha = glow.value
                        val radius = glowRadius.toPx()
                        renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Decal) else null
                    }
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    // The glow is drawn around the padded text, like the other two copies, so the
                    // text starts at the same inset and risen letters stay inside the buffer.
                    .drawWithContent {
                        val measured = layout ?: return@drawWithContent
                        glowGrown(measured, line, drawnAt.longValue, glowRoom.toPx(), WORD_RISE.toPx(), growth)
                    }
                    .then(room),
            )
        }
        Spacer(
            Modifier.matchParentSize().drawBehind {
                val measured = layout ?: return@drawBehind
                val position = drawnAt.longValue
                val revealed = when {
                    position >= line.endMs -> Float.MAX_VALUE
                    position < line.animatesFromMs -> return@drawBehind
                    sweepMode == StudioPrefs.SWEEP_SMOOTH && position <= line.timeMs -> return@drawBehind
                    else -> line.litChars(position, sweepMode)
                }
                val inset = glowRoom.toPx()
                // Each slice of a lifted line shows one row of the text, so only that row is drawn.
                val pass: DrawScope.(Int) -> Unit = { row ->
                    translate(inset, inset) { sweepText(measured, revealed, line.sweepSpans, feather, lit.value, edge, row) }
                }
                if (rise && line.words.isNotEmpty()) riseWith(measured, line, position, inset, WORD_RISE.toPx(), growth, pass)
                else pass(ALL_ROWS)
            },
        )
    }
}

private fun DrawScope.clipShiftedDown(left: Float, top: Float, right: Float, bottom: Float, dy: Float, block: DrawScope.() -> Unit) {
    clipRect(left = left, top = top, right = right, bottom = bottom) { translate(top = dy) { block() } }
}

private fun ContentDrawScope.glowGrown(layout: TextLayoutResult, line: StudioLine, positionMs: Long, inset: Float, peak: Float, growth: CharGrowth) {
    if (!line.isGrowing(positionMs)) return
    val em = layout.layoutInput.style.fontSize.toPx()
    val length = layout.layoutInput.text.length
    for (word in line.growingWords) {
        if (positionMs < word.startMs || positionMs > word.restsAtMs) continue
        val span = line.wordSpans[word.index]
        val fall = line.wordFall(word.index, positionMs)
        for (char in span.first..minOf(span.last, length - 1)) {
            word.sampleInto(char - span.first, positionMs, growth)
            if (growth.bloom <= 0.01f) continue
            val visualLine = layout.getLineForOffset(char)
            val from = layout.xOn(char, visualLine, inset)
            val to = layout.xOn(char + 1, visualLine, inset)
            if (to <= from) continue
            val dx = growth.shift * em
            val dy = -growth.rise * peak * fall
            val rowTop = layout.getLineTop(visualLine) + inset
            val bottom = layout.getLineBottom(visualLine) + inset
            val overhang = (to - from) * (growth.scale - 1f) / 2f
            clipRect(left = from - overhang + dx, top = rowTop - peak * GROW_HEADROOM, right = to + overhang + dx, bottom = bottom) {
                translate(left = dx, top = dy) {
                    scale(growth.scale, growth.scale, Offset((from + to) / 2f, (rowTop + bottom) / 2f)) {
                        this@glowGrown.drawContent()
                    }
                }
                drawRect(color = Color.White.copy(alpha = growth.bloom.coerceIn(0f, 1f)), blendMode = BlendMode.DstIn)
            }
        }
    }
}

/**
 * Draws [body] (one copy of the line) with each word raised as it is sung and each held word
 * grown letter by letter: the copy is drawn once per slice, clipped to the slice and moved.
 */
private fun DrawScope.riseWith(
    layout: TextLayoutResult, line: StudioLine, positionMs: Long, inset: Float, peak: Float, growth: CharGrowth,
    body: DrawScope.(row: Int) -> Unit,
) {
    if (!line.isLifted(positionMs)) {
        body(ALL_ROWS)
        return
    }
    val em = layout.layoutInput.style.fontSize.toPx()
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val top = layout.getLineTop(visualLine) + inset
        val bottom = layout.getLineBottom(visualLine) + inset
        var at = lineStart
        var edge = layout.getLineLeft(visualLine) + inset
        for (index in line.words.indices) {
            val span = line.wordSpans[index]
            val start = maxOf(span.first, lineStart)
            val end = minOf(span.last + 1, lineEnd)
            if (start >= end) continue
            val held = line.growingAt(index)?.takeIf { positionMs in it.startMs..it.restsAtMs }
            val lift = line.wordLift(index, positionMs)
            if (held == null && lift <= 0.01f) continue
            val from = layout.xOn(start, visualLine, inset)
            val to = layout.xOn(end, visualLine, inset)
            if (to <= from) continue
            if (start > at) sliceRisen(edge, top, from, bottom, 0f, visualLine, body)
            if (held != null) growEach(layout, held, line, positionMs, visualLine, start, end, top, bottom, inset, peak, em, growth, body)
            else sliceRisen(from, top - peak, to, bottom, -lift * peak, visualLine, body)
            at = end
            edge = to
        }
        if (at < lineEnd) sliceRisen(edge, top, layout.getLineRight(visualLine) + inset, bottom, 0f, visualLine, body)
    }
}

private fun DrawScope.growEach(
    layout: TextLayoutResult, word: GrowingWord, line: StudioLine, positionMs: Long, visualLine: Int,
    start: Int, end: Int, top: Float, bottom: Float, inset: Float, peak: Float, em: Float, growth: CharGrowth,
    body: DrawScope.(row: Int) -> Unit,
) {
    val fall = line.wordFall(word.index, positionMs)
    val first = line.wordSpans[word.index].first
    val ceiling = top - peak * GROW_HEADROOM
    val middle = (top + bottom) / 2f
    for (char in start until end) {
        word.sampleInto(char - first, positionMs, growth)
        val from = layout.xOn(char, visualLine, inset)
        val to = layout.xOn(char + 1, visualLine, inset)
        if (to <= from) continue
        val dx = growth.shift * em
        val dy = -growth.rise * peak * fall
        val overhang = (to - from) * (growth.scale - 1f) / 2f
        clipShiftedDown(from - overhang + dx, ceiling, to + overhang + dx, bottom, dy) {
            translate(left = dx) {
                scale(growth.scale, growth.scale, Offset((from + to) / 2f, middle)) { body(visualLine) }
            }
        }
    }
}

private fun TextLayoutResult.xOn(offset: Int, visualLine: Int, inset: Float): Float {
    val lineStart = getLineStart(visualLine)
    val lineEndVisible = getLineEnd(visualLine, visibleEnd = true)
    val lineLeft = getLineLeft(visualLine) + inset
    val lineRight = getLineRight(visualLine) + inset
    val rtl = getParagraphDirection(lineStart.coerceIn(0, (layoutInput.text.length - 1).coerceAtLeast(0))) == ResolvedTextDirection.Rtl
    return when {
        offset <= lineStart -> if (rtl) lineRight else lineLeft
        offset >= lineEndVisible -> if (rtl) lineLeft else lineRight
        else -> (getHorizontalPosition(offset, usePrimaryDirection = true) + inset).coerceIn(lineLeft, lineRight)
    }
}

private fun DrawScope.sliceRisen(from: Float, top: Float, to: Float, bottom: Float, dy: Float, row: Int, body: DrawScope.(row: Int) -> Unit) {
    if (to <= from) return
    clipShiftedDown(from, top, to, bottom, dy) { body(row) }
}

/** Passed to a draw body of [riseWith] when the whole text is drawn at once, not one row. */
private const val ALL_ROWS = -1

private fun horizontalAt(layout: TextLayoutResult, chars: Float, visualLine: Int, spans: List<IntRange>): Float {
    val lineStart = layout.getLineStart(visualLine)
    val lineEndVisible = layout.getLineEnd(visualLine, visibleEnd = true)
    val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
    val word = spans.firstOrNull { chars >= it.first && chars < it.last + 1 }
    if (word != null && word.first >= lineStart && word.last + 1 <= lineEndVisible) {
        val from = layout.xOn(word.first, visualLine, 0f)
        val to = layout.xOn(word.last + 1, visualLine, 0f)
        return from + (to - from) * (chars - word.first) / (word.last + 1 - word.first)
    }
    val index = chars.toInt().coerceIn(lineStart, lineEndAll)
    val here = layout.xOn(index, visualLine, 0f)
    val rawNext = index + 1
    val textLen = layout.layoutInput.text.length
    val spills = layout.getLineForOffset(rawNext.coerceIn(0, textLen)) != visualLine
    val next = if (spills) {
        if (rawNext > lineEndVisible) {
            val rtl = layout.getParagraphDirection(lineStart.coerceIn(0, (textLen - 1).coerceAtLeast(0))) == ResolvedTextDirection.Rtl
            if (rtl) layout.getLineLeft(visualLine) else layout.getLineRight(visualLine)
        } else {
            layout.xOn(rawNext.coerceAtMost(lineEndVisible), visualLine, 0f)
        }
    } else {
        layout.xOn(rawNext, visualLine, 0f)
    }
    return here + (next - here) * (chars - index)
}

/**
 * The soft leading edge of the sweep: the lit colour fading to nothing, kept between frames.
 * Only its position changes from frame to frame, through the local matrix of one reusable
 * gradient; a new gradient is made only when the colour changes.
 */
private class SweepEdge {
    private var color = Color.Unspecified
    private var shader: android.graphics.LinearGradient? = null
    private var brush: Brush? = null
    private val matrix = android.graphics.Matrix()

    /** A brush that is [lit] at [start] and transparent at [end], with clamped ends. */
    fun brush(lit: Color, start: Float, end: Float): Brush {
        var gradient = shader
        if (gradient == null || lit != color) {
            color = lit
            gradient = android.graphics.LinearGradient(
                0f, 0f, 1f, 0f, lit.toArgb(), lit.copy(alpha = 0f).toArgb(), android.graphics.Shader.TileMode.CLAMP,
            )
            shader = gradient
            brush = ShaderBrush(gradient)
        }
        matrix.setScale(end - start, 1f)
        matrix.postTranslate(start, 0f)
        gradient.setLocalMatrix(matrix)
        return brush!!
    }
}

/**
 * Draws the lit copy of [layout] over the part sung so far, [revealedChars] characters (at
 * least the whole text for [Float.MAX_VALUE]), with a soft edge ahead of the boundary.
 *
 * The fully lit part replaces the pixels beneath it (blend mode Src). The lit colour is opaque, so
 * inside the line this is the same as drawing over the dim copy, and it stays the same when the
 * line's opacity is applied to each drawing on its own: the dim copy does not show through. The
 * soft edge is drawn over the dim copy as before; it exists only on the line being sung, which is
 * fully opaque once it has faded in.
 */
private fun DrawScope.sweepText(
    layout: TextLayoutResult, revealedChars: Float, spans: List<IntRange>, feather: Boolean,
    lit: Color, edge: SweepEdge, row: Int = ALL_ROWS,
) {
    if (revealedChars <= 0f) return
    val solidBlend = if (lit.alpha >= 1f) BlendMode.Src else BlendMode.SrcOver
    val textLen = layout.layoutInput.text.length
    if (revealedChars >= textLen) {
        drawText(layout, color = lit, shadow = Shadow.None, blendMode = solidBlend)
        return
    }
    val offset = layout.getLineStart(0).coerceIn(0, (textLen - 1).coerceAtLeast(0))
    val rtl = layout.getParagraphDirection(offset) == ResolvedTextDirection.Rtl
    val firstRow = if (row == ALL_ROWS) 0 else row
    val lastRow = if (row == ALL_ROWS) layout.lineCount - 1 else row
    for (visualLine in firstRow..lastRow) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
        if (revealedChars <= lineStart) return
        val cut = revealedChars < lineEndAll
        val charPos = if (cut) horizontalAt(layout, revealedChars, visualLine, spans)
        else if (rtl) layout.getLineLeft(visualLine) else layout.getLineRight(visualLine)
        val lineLeft = layout.getLineLeft(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        val safe = charPos.coerceIn(lineLeft, lineRight)
        val featherPx = if (feather && cut) minOf(WIPE_FEATHER.toPx(), if (rtl) lineRight - safe else safe - lineLeft) else 0f
        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        // The fully lit part: from the line's start up to the boundary.
        val solidLeft = if (rtl) safe else lineLeft
        val solidRight = if (rtl) lineRight else safe
        if (solidLeft < solidRight) {
            clipRect(left = solidLeft, top = top, right = solidRight, bottom = bottom) {
                drawText(layout, color = lit, shadow = Shadow.None, blendMode = solidBlend)
            }
        }
        if (featherPx < 0.5f) continue
        // The soft edge: from the boundary, the lit copy fades out over the dim copy.
        val far = if (rtl) (safe - featherPx).coerceAtLeast(lineLeft) else (safe + featherPx).coerceAtMost(lineRight)
        val fadeLeft = minOf(safe, far)
        val fadeRight = maxOf(safe, far)
        if (fadeLeft >= fadeRight) continue
        val brush = edge.brush(lit, safe, if (rtl) safe - featherPx else safe + featherPx)
        clipRect(left = fadeLeft, top = top, right = fadeRight, bottom = bottom) {
            drawText(layout, brush = brush, alpha = 1f, shadow = Shadow.None)
        }
    }
}

private fun Modifier.revealBacking(progress: State<Float>, origin: Float): Modifier = this.layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val open = progress.value
    val rise = BACKING_RISE.toPx()
    layout(placeable.width, (placeable.height * open).roundToInt()) {
        placeable.placeWithLayer(0, 0) {
            alpha = (open * BACKING_FADE_LEAD).coerceAtMost(1f)
            translationY = rise * (1f - open)
            val grow = BACKING_REST_SCALE + (1f - BACKING_REST_SCALE) * open
            scaleX = grow
            scaleY = grow
            transformOrigin = TransformOrigin(origin, 0f)
        }
    }
}

/** Placeholder rows with a moving shine while lyrics load. */
@Composable
fun StudioSkeleton(modifier: Modifier = Modifier) {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val sweep = if (active) {
        rememberInfiniteTransition(label = "lyricsSkeleton").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1_400, easing = LinearEasing)),
            label = "sweep",
        )
    } else null
    BoxWithConstraints(modifier.padding(top = 40.dp)) {
        val column = maxWidth
        Column(verticalArrangement = Arrangement.spacedBy(35.dp)) {
            SKELETON_BLOCKS.forEach { rows ->
                Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    rows.forEach { fraction ->
                        Box(
                            Modifier.fillMaxWidth(fraction).height(26.dp).clip(RoundedCornerShape(4.dp)).redrawnAlone().drawWithCache {
                                val full = column.toPx()
                                val band = full * 0.45f
                                val base = Color.White.copy(alpha = 0.12f)
                                // Cache one band-width gradient and translate it during draw so
                                // sweeping does not rebuild Brush shaders on every frame.
                                val brush = Brush.horizontalGradient(
                                    listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.10f)),
                                    startX = 0f, endX = band,
                                )
                                onDrawBehind {
                                    if (sweep == null) {
                                        drawRect(base)
                                    } else {
                                        val startX = -band + sweep.value * (full + band * 2)
                                        translate(left = startX) {
                                            drawRect(brush, topLeft = Offset(-startX, 0f), size = size)
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reports when a finger goes down on the list and when the last one lifts. The events are only
 * observed, never consumed, so taps, long presses and scrolling behave as before.
 */
private fun Modifier.noticeHold(onHold: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onHold(true)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        } finally {
            onHold(false)
        }
    }
}

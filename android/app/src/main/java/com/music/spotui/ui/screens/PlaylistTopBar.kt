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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import kotlin.math.roundToInt

/** Height of the bar's row under the status bar. */
private val BAR_ROW = 58.dp

/** Where a pinned cover's top edge stays, measured from the bottom of the status bar. */
private val PIN_LINE = 23.dp

/** The size a pinned cover shrinks to before it rises and fades out. */
private val PINNED_COVER = 96.dp

/** Scrolling over which the bar's backdrop fades in once the cover has gone. */
private val BACKDROP_FADE = 40.dp

/** Shortest and longest scrolling over which the bar's title fades in. */
private val TITLE_FADE_MIN = 48.dp
private val TITLE_FADE_MAX = 160.dp
private val TITLE_FADE_DEFAULT = 72.dp

/** Space the scroll thumb leaves under the status bar for the top bar. */
internal val PLAYLIST_BAR_CLEARANCE: Dp
    @Composable get() = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() } + BAR_ROW + 4.dp

/** Size of the round play control in a list header and on the bar. */
internal val PLAY_CONTROL = 48.dp

/**
 * Distances between the header's play control and the bar's lower edge over which the options
 * control at the top right fades out, so it is gone before the play control docks there.
 */
private val MORE_FADE_END = 41.dp
private val MORE_FADE_START = 63.dp

/** Space above and below the tool chips while they are held under the bar. */
internal val TOOLS_GAP = 12.dp

/** How the first element of a list header (its cover, picture or title) leaves as the list scrolls. */
internal enum class CollapseStyle {
    /**
     * Playlists: the cover scrolls until its top edge reaches the pin line under the status bar,
     * then stays there and shrinks with its lower edge on the scrolling content. At its smallest
     * size it moves up with the content and fades out, and it is gone when its lower edge meets
     * the bar's lower edge.
     */
    PIN,

    /**
     * Albums, a full-width picture or a title: the element moves with the content and fades out
     * evenly from its resting place until its lower edge meets the bar's lower edge.
     */
    SCROLL,
}

/**
 * The scroll state of a playlist, album or Liked Songs screen as its top bar sees it, with the
 * positions in the list header that the bar follows.
 *
 * Positions are in pixels from the header's top edge, so they do not change while the list
 * scrolls; the header reports them when it is placed ([collapseHeader], [collapseAnchor]). Every
 * value the bar and the header draw with is computed from the header's offset in the list, read
 * while drawing, so scrolling changes no composition.
 *
 * The order on screen follows the header from top to bottom: the cover and the header's title
 * fade out together; once the cover has gone the bar's backdrop fades in over [BACKDROP_FADE];
 * once the header's title has passed under the bar, the bar's title fades in until the action
 * row reaches the bar; and the play control stops on the bar's lower edge.
 */
@Stable
class PlaylistCollapse internal constructor(
    internal val listState: LazyListState,
    private val headerKey: String,
    internal val style: CollapseStyle,
) {
    internal var header: LayoutCoordinates? = null

    /** The first element of the header: its lower edge and height. */
    internal var leadBottom by mutableFloatStateOf(Float.NaN)
    internal var leadHeight by mutableFloatStateOf(Float.NaN)

    /** The vertical centre of the header's title. */
    internal var titleCenter by mutableFloatStateOf(Float.NaN)
    internal var playCenter by mutableStateOf(Offset.Unspecified)
    internal var playRadius by mutableFloatStateOf(0f)

    /** The bottom of the status bar, the bar's lower edge and the display density, set by [PlaylistTopBar]. */
    internal var statusBottom by mutableFloatStateOf(0f)
    internal var barBottom by mutableFloatStateOf(0f)
    internal var density by mutableFloatStateOf(1f)

    /**
     * The header's top edge in the list: 0 at rest, negative once the list has scrolled, positive
     * while the find bar above it is open, and negative infinity once it has left the screen.
     */
    internal fun headerTop(): Float {
        val items = listState.layoutInfo.visibleItemsInfo
        // Before the first layout nothing is known yet; the screen is treated as at rest.
        if (items.isEmpty()) return 0f
        for (index in items.indices) {
            val item = items[index]
            if (item.key == headerKey) return item.offset.toFloat()
        }
        return Float.NEGATIVE_INFINITY
    }

    /** Height of the header item while it is on screen, or 0. */
    internal fun headerSize(): Int {
        val items = listState.layoutInfo.visibleItemsInfo
        for (index in items.indices) {
            val item = items[index]
            if (item.key == headerKey) return item.size
        }
        return 0
    }

    /** Whether the bar may show: the list is scrolled and the find field is not in use. */
    internal fun barShown(top: Float = headerTop()): Boolean = top <= 0f && !PlaylistFindState.isActive()

    private val pinTop: Float get() = statusBottom + PIN_LINE.value * density
    private val pinnedSize: Float get() = PINNED_COVER.value * density

    /**
     * The opacity of the header's cover and title, 1 to 0. It falls evenly over the cover's last
     * stretch of travel ([CollapseStyle]) and is 0 once the cover's lower edge has met the bar.
     */
    internal fun leadAlpha(top: Float = headerTop()): Float {
        if (top >= 0f) return 1f
        if (top == Float.NEGATIVE_INFINITY) return 0f
        val bottom = leadBottom
        if (bottom.isNaN()) return 1f
        val span = when (style) {
            CollapseStyle.PIN -> pinTop + minOf(pinnedSize, leadHeight.takeUnless { it.isNaN() } ?: pinnedSize) - barBottom
            CollapseStyle.SCROLL -> bottom - barBottom
        }.coerceAtLeast(1f)
        return ((top + bottom - barBottom) / span).coerceIn(0f, 1f)
    }

    /**
     * The scale of a pinned cover ([CollapseStyle.PIN]), drawn from its lower edge: 1 until its top
     * reaches the pin line, then the space between the pin line and the cover's lower edge, down
     * to [PINNED_COVER].
     */
    internal fun leadScale(top: Float = headerTop()): Float {
        if (style != CollapseStyle.PIN) return 1f
        val size = leadHeight
        val bottom = leadBottom
        if (size.isNaN() || bottom.isNaN() || size <= 0f) return 1f
        if (top == Float.NEGATIVE_INFINITY) return minOf(pinnedSize, size) / size
        val shown = (top + bottom - pinTop).coerceIn(minOf(pinnedSize, size), size)
        return shown / size
    }

    /**
     * The opacity of the bar's backdrop, 0 to 1: it fades in, easing out, over the
     * [BACKDROP_FADE] of scrolling after the cover's lower edge has met the bar.
     */
    internal fun backdrop(top: Float = headerTop()): Float {
        if (!barShown(top)) return 0f
        if (top == Float.NEGATIVE_INFINITY) return 1f
        val bottom = leadBottom.takeUnless { it.isNaN() } ?: barBottom
        val passed = ((barBottom - (top + bottom)) / (BACKDROP_FADE.value * density)).coerceIn(0f, 1f)
        return 1f - (1f - passed) * (1f - passed)
    }

    /**
     * The opacity of the bar's title, 0 to 1. It starts once the backdrop is in and the header's
     * title has passed under the bar, and rises evenly until the header's action row reaches the
     * bar, within [TITLE_FADE_MIN] and [TITLE_FADE_MAX] of scrolling.
     */
    internal fun titleAlpha(top: Float = headerTop()): Float {
        if (!barShown(top)) return 0f
        if (top == Float.NEGATIVE_INFINITY) return 1f
        val scrolled = -top
        val unit = density
        val lead = leadBottom.takeUnless { it.isNaN() } ?: barBottom
        val backdropIn = lead - barBottom + BACKDROP_FADE.value * unit
        val center = titleCenter
        val titleGone = if (center.isNaN()) backdropIn else center - barBottom
        val start = maxOf(backdropIn, titleGone)
        val action = if (playCenter.isSpecified) playCenter.y - playRadius else Float.NaN
        val length = if (center.isNaN() || action.isNaN()) {
            TITLE_FADE_DEFAULT.value * unit
        } else {
            (action - center).coerceIn(TITLE_FADE_MIN.value * unit, TITLE_FADE_MAX.value * unit)
        }
        return ((scrolled - start) / length).coerceIn(0f, 1f)
    }

    /**
     * The opacity of the round shade behind the back arrow: full over the header, lighter once
     * the backdrop is in, and gone once the bar's title is in.
     */
    internal fun shade(top: Float = headerTop()): Float =
        (1f - 0.7f * backdrop(top)) * (1f - titleAlpha(top))

    /**
     * The opacity of the options control at the top right, 1 to 0. It fades out while the header's
     * play control comes up to the bar, between [MORE_FADE_START] and [MORE_FADE_END] above the
     * bar's lower edge, because the play control takes its place once docked.
     */
    internal fun moreAlpha(top: Float = headerTop()): Float {
        if (top == Float.NEGATIVE_INFINITY) return 0f
        val center = playCenter
        if (top > 0f || !center.isSpecified) return 1f
        val distance = top + center.y - barBottom
        val end = MORE_FADE_END.value * density
        val start = MORE_FADE_START.value * density
        return ((distance - end) / (start - end)).coerceIn(0f, 1f)
    }

    /**
     * How far below its resting place the back control is drawn, or null when it is hidden. It
     * stays in place while the bar may show and while the find row above the header is open,
     * because the find field opens below the control's row. With the find field in use and the
     * list scrolled, it moves up with the header and is hidden once the header has left the
     * screen or is folded too short to hold its back row.
     */
    internal fun backOffset(): Float? {
        val top = headerTop()
        if (barShown(top) || top >= 0f) return 0f
        if (top == Float.NEGATIVE_INFINITY || headerSize() < barBottom) return null
        return top
    }

    /** The header's tool chips: the top edge and height of their row, reported by [collapseTools]. */
    internal var toolsTop by mutableFloatStateOf(Float.NaN)
    internal var toolsHeight by mutableFloatStateOf(0f)

    /** The positions the header reported, in the order [restoreAnchors] reads them. */
    internal fun savedAnchors(): FloatArray = floatArrayOf(
        leadBottom,
        leadHeight,
        titleCenter,
        if (playCenter.isSpecified) playCenter.x else Float.NaN,
        if (playCenter.isSpecified) playCenter.y else Float.NaN,
        playRadius,
        toolsTop,
        toolsHeight,
    )

    /** Takes back positions from [savedAnchors], so the bar can follow a header that is not composed. */
    internal fun restoreAnchors(saved: FloatArray) {
        if (saved.size < 8) return
        leadBottom = saved[0]
        leadHeight = saved[1]
        titleCenter = saved[2]
        playCenter = if (saved[3].isNaN() || saved[4].isNaN()) Offset.Unspecified else Offset(saved[3], saved[4])
        playRadius = saved[5]
        toolsTop = saved[6]
        toolsHeight = saved[7]
    }

    /**
     * Whether the tool chips are held under the bar. Once their row comes within [TOOLS_GAP] of
     * the bar's lower edge it stays there, on a strip of the page colour, until the list scrolls
     * back, as in the official app ([PinnedToolChips]).
     */
    internal fun toolsPinned(top: Float = headerTop()): Boolean {
        val chips = toolsTop
        if (chips.isNaN() || !barShown(top)) return false
        if (top == Float.NEGATIVE_INFINITY) return true
        return top + chips <= barBottom + TOOLS_GAP.value * density
    }

    /**
     * Where the bar draws the play control: the centre of the header's own control once that
     * control reaches the bar, then the bar's lower edge. Null while the header's control is clear
     * of the bar; the header then draws it, so exactly one is shown ([collapsePlayAnchor]).
     */
    internal fun playY(top: Float = headerTop()): Float? {
        if (PlaylistFindState.isActive()) return null
        val center = playCenter
        if (!center.isSpecified) return null
        if (top == Float.NEGATIVE_INFINITY) return barBottom
        if (top > 0f) return null
        val y = top + center.y
        return if (y - playRadius < barBottom) maxOf(y, barBottom) else null
    }
}

/**
 * The [PlaylistCollapse] of a screen whose header item has the key [headerKey].
 *
 * The positions the header reported are saved with the screen. Opening Now Playing or another
 * page disposes the screen's composition, and the list then returns at its saved scroll position;
 * when that position is past the header, the header is not composed again until the list is
 * scrolled back, so without the saved positions the bar could not place the pinned tool chips or
 * the docked play control.
 */
@Composable
internal fun rememberPlaylistCollapse(
    listState: LazyListState,
    headerKey: String,
    style: CollapseStyle = CollapseStyle.SCROLL,
): PlaylistCollapse = rememberSaveable(
    listState,
    headerKey,
    style,
    saver = Saver(
        save = { it.savedAnchors() },
        restore = { saved -> PlaylistCollapse(listState, headerKey, style).apply { restoreAnchors(saved) } },
    ),
) { PlaylistCollapse(listState, headerKey, style) }

/** Marks the root of the list header, which the other anchors are measured from. */
internal fun Modifier.collapseHeader(collapse: PlaylistCollapse?): Modifier =
    if (collapse == null) this else onPlaced { collapse.header = it }

/**
 * Reports this element's bounds in the header to [collapse]. The header is placed before its
 * children ([onPlaced]), so its coordinates are known when the child's are reported. The bounds
 * are those of the element before any layer drawn inside it, so a scaled cover reports its
 * layout size.
 */
internal fun Modifier.collapseAnchor(collapse: PlaylistCollapse?, report: PlaylistCollapse.(Rect) -> Unit): Modifier =
    if (collapse == null) {
        this
    } else {
        onPlaced { coordinates ->
            val header = collapse.header ?: return@onPlaced
            if (!header.isAttached || !coordinates.isAttached) return@onPlaced
            collapse.report(header.localBoundingBoxOf(coordinates, clipBounds = false))
        }
    }

/**
 * The header's cover or picture as the list scrolls ([CollapseStyle]): it reports its bounds and
 * is drawn scaled from its lower edge and faded by [PlaylistCollapse.leadAlpha].
 */
internal fun Modifier.collapsingCover(collapse: PlaylistCollapse?): Modifier =
    if (collapse == null) {
        this
    } else {
        collapseAnchor(collapse) {
            leadBottom = it.bottom
            leadHeight = it.height
        }.graphicsLayer {
            val top = collapse.headerTop()
            val scale = collapse.leadScale(top)
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0.5f, 1f)
            alpha = collapse.leadAlpha(top)
        }
    }

/**
 * The header's title: it reports its centre, which times the bar's title, and fades out with
 * the cover. With [lead] it is the header's first element itself (a header with no cover).
 */
internal fun Modifier.collapsingTitle(collapse: PlaylistCollapse?, lead: Boolean = false): Modifier =
    if (collapse == null) {
        this
    } else {
        collapseAnchor(collapse) {
            titleCenter = it.center.y
            if (lead) {
                leadBottom = it.bottom
                leadHeight = it.height
            }
        }.graphicsLayer { alpha = collapse.leadAlpha() }
    }

/**
 * Reports the header's tool chips to [collapse]. They are hidden while the pinned copy under the
 * bar is shown in their place ([PlaylistCollapse.toolsPinned]), so the two are never drawn at once.
 */
internal fun Modifier.collapseTools(collapse: PlaylistCollapse?): Modifier {
    if (collapse == null) return this
    return collapseAnchor(collapse) { bounds ->
        toolsTop = bounds.top
        toolsHeight = bounds.height
    }.graphicsLayer { alpha = if (collapse.toolsPinned()) 0f else 1f }
}

/**
 * Reports the header's play control to [collapse]. The position is kept after the header leaves
 * the list's composition far down the list, because the bar keeps drawing the control docked on
 * its edge; a screen with nothing to play passes no play action to the bar instead. The header's
 * control is hidden while the bar draws the control in its place, so the two are never drawn at
 * once.
 */
internal fun Modifier.collapsePlayAnchor(collapse: PlaylistCollapse?): Modifier {
    if (collapse == null) return this
    return collapseAnchor(collapse) { bounds ->
        playCenter = bounds.center
        playRadius = bounds.height / 2f
    }.graphicsLayer { alpha = if (collapse.playY() == null) 1f else 0f }
}

/**
 * The round play control of a list header. The top bar draws the same control, so where the two
 * meet the hand-over cannot be seen.
 */
@Composable
internal fun PlaylistPlayCircle(playing: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(PLAY_CONTROL).clip(CircleShape).background(ZiroRed),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(id = if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
            contentDescription = null,
            tint = ZiroBackground,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * The layers of a list header's tinted backdrop ([playlistAmbience]) for one size: the cover's
 * colours as a vertical gradient with two soft glows, darkened slightly, settling to one colour
 * at the top edge and fading into the page background at the bottom.
 */
internal class AmbienceLayers(palette: CoverPaletteColors, private val size: Size, background: Color) {
    private val primary = Offset(size.width * 0.28f, size.height * 0.35f)
    private val secondary = Offset(size.width * 0.88f, size.height * 0.38f)
    private val primaryRadius = (size.maxDimension * 0.72f).coerceAtLeast(1f)
    private val secondaryRadius = (size.maxDimension * 0.8f).coerceAtLeast(1f)
    private val base = Brush.verticalGradient(listOf(palette.secondary, palette.primary, background))
    private val primaryGlow = Brush.radialGradient(
        listOf(palette.accent.copy(alpha = 0.58f), Color.Transparent),
        center = primary,
        radius = primaryRadius,
    )
    private val secondaryGlow = Brush.radialGradient(
        listOf(palette.primary.copy(alpha = 0.52f), Color.Transparent),
        center = secondary,
        radius = secondaryRadius,
    )
    private val edge = playlistTopColor(palette)
    private val top = Brush.verticalGradient(0f to edge, 0.16f to edge.copy(alpha = 0f))
    private val fade = Brush.verticalGradient(
        0f to background.copy(alpha = 0f),
        0.42f to background.copy(alpha = 0.12f),
        0.72f to background.copy(alpha = 0.78f),
        0.93f to background,
        1f to background,
    )

    fun draw(scope: androidx.compose.ui.graphics.drawscope.DrawScope) = with(scope) {
        drawRect(base, size = size)
        drawCircle(primaryGlow, primaryRadius, primary)
        drawCircle(secondaryGlow, secondaryRadius, secondary)
        drawRect(Color.Black.copy(alpha = 0.2f), size = size)
        // The top edge settles to one colour, the one the find bar above it is filled with.
        drawRect(top, size = size)
        drawRect(fade, size = size)
    }
}

/** The page background the header backdrops fade into. */
internal fun pageBackground(): Color = Color(ThemeStore.map(AppBackground.toArgb()))

/**
 * The colour the upper part of a header backdrop ([AmbienceLayers]) shows on average, worked out
 * from the same layers on a grid of points across its width and from 12 % to 48 % of its height.
 * Gradients towards a transparent colour are taken as the platform draws them, with the colour
 * channels fading together with the opacity.
 */
internal fun ambienceTone(palette: CoverPaletteColors, width: Float, height: Float, background: Color): Color {
    val maxDimension = maxOf(width, height)
    val primaryCenter = Offset(width * 0.28f, height * 0.35f)
    val secondaryCenter = Offset(width * 0.88f, height * 0.38f)
    val primaryRadius = (maxDimension * 0.72f).coerceAtLeast(1f)
    val secondaryRadius = (maxDimension * 0.8f).coerceAtLeast(1f)
    val edge = playlistTopColor(palette)
    var red = 0f
    var green = 0f
    var blue = 0f
    var count = 0
    for (row in 0 until 4) {
        val y = height * (0.12f + 0.12f * row)
        val t = y / height
        for (column in 0 until 5) {
            val x = width * (0.1f + 0.2f * column)
            val point = Offset(x, y)
            var color = if (t < 0.5f) lerp(palette.secondary, palette.primary, t * 2f)
            else lerp(palette.primary, background, (t - 0.5f) * 2f)
            color = overGlow(color, palette.accent, 0.58f, (point - primaryCenter).getDistance() / primaryRadius)
            color = overGlow(color, palette.primary, 0.52f, (point - secondaryCenter).getDistance() / secondaryRadius)
            color = lerp(color, Color.Black, 0.2f)
            if (t < 0.16f) color = lerp(color, edge, 1f - t / 0.16f)
            color = lerp(color, background, fadeAlpha(t))
            red += color.red
            green += color.green
            blue += color.blue
            count++
        }
    }
    return Color(red / count, green / count, blue / count)
}

/** A radial glow of [glow] at [alpha] over [under], at [distance] (0 at the centre, 1 at the rim). */
private fun overGlow(under: Color, glow: Color, alpha: Float, distance: Float): Color {
    val strength = 1f - distance.coerceIn(0f, 1f)
    val shown = alpha * strength
    return Color(
        red = glow.red * strength * shown + under.red * (1f - shown),
        green = glow.green * strength * shown + under.green * (1f - shown),
        blue = glow.blue * strength * shown + under.blue * (1f - shown),
    )
}

/** The opacity of the page background over a header backdrop at [t] of its height ([AmbienceLayers]). */
private fun fadeAlpha(t: Float): Float = when {
    t <= 0.42f -> 0.12f * t / 0.42f
    t <= 0.72f -> 0.12f + 0.66f * (t - 0.42f) / 0.30f
    t <= 0.93f -> 0.78f + 0.22f * (t - 0.72f) / 0.21f
    else -> 1f
}

/**
 * The two colours of the bar's backdrop, top and bottom: the colour the header's backdrop shows
 * ([ambienceTone]) mixed into the page background, stronger at the top, so the bar is a darker
 * gradient of the colours the header had.
 */
internal fun barColors(palette: CoverPaletteColors, width: Float, background: Color): Pair<Color, Color> {
    // A playlist's header backdrop runs from the status bar down to its action row, about a
    // quarter taller than the screen is wide.
    val tone = ambienceTone(palette, width, width * 1.25f, background)
    return lerp(background, tone, 0.82f) to lerp(background, tone, 0.5f)
}

/**
 * The top bar of the playlist, album and Liked Songs screens, drawn over the list.
 *
 * At rest the bar is see-through: the header's backdrop runs up under the status bar and only the
 * back arrow shows, on a round shade. As the list scrolls the cover and the header's title fade
 * out ([CollapseStyle]); once the cover has gone the bar's backdrop, a vertical gradient of the
 * cover's colour, fades in, and once the header's title has passed under it the bar's title fades
 * in. Every step follows the scroll position, so the bar moves exactly with the finger at any
 * speed and returns the same way. The play control is drawn by the header until it reaches the
 * bar, then by the bar, docked on the bar's lower edge, so there is always exactly one. While the
 * find bar above the header is open, or the find field is in use, the bar stays clear and the
 * back control moves with the header. With [onMore] an options control sits at the top right on
 * the same round shade; it fades out as the play control comes up, which then takes its place.
 * [barGradient], when given, sets the backdrop's top and bottom colours instead of the cover's.
 */
@Composable
internal fun PlaylistTopBar(
    collapse: PlaylistCollapse,
    title: String,
    palette: CoverPaletteColors,
    playing: Boolean,
    onBack: () -> Unit,
    onPlay: (() -> Unit)?,
    onMore: (() -> Unit)? = null,
    barGradient: Pair<Color, Color>? = null,
) {
    val density = LocalDensity.current
    val statusPx = WindowInsets.statusBars.getTop(density)
    val barBottom = statusPx + with(density) { BAR_ROW.toPx() }
    SideEffect {
        collapse.statusBottom = statusPx.toFloat()
        collapse.barBottom = barBottom
        collapse.density = density.density
    }
    val statusDp = with(density) { statusPx.toDp() }
    val solid by remember(collapse) { derivedStateOf { collapse.backdrop() > 0.5f } }
    val playShown by remember(collapse) { derivedStateOf { collapse.playY() != null } }
    val backHidden by remember(collapse) { derivedStateOf { collapse.backOffset() == null } }

    Box(Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(with(density) { barBottom.toDp() })
                // Once the backdrop is in, the bar takes the taps that land on it, so the rows
                // that pass under it cannot be opened through it.
                .then(if (solid) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
                .drawWithCache {
                    val (upper, lower) = barGradient ?: barColors(palette, size.width, pageBackground())
                    val brush = Brush.verticalGradient(listOf(upper, lower))
                    onDrawBehind {
                        val shown = collapse.backdrop()
                        if (shown > 0f) drawRect(brush, alpha = shown)
                    }
                },
        )
        Text(
            text = Lang.name(title),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusDp)
                .height(BAR_ROW)
                .wrapContentHeight(Alignment.CenterVertically)
                // Clear of the back control on the left and the docked play control on the right.
                .padding(horizontal = 84.dp)
                .graphicsLayer { alpha = collapse.titleAlpha() },
            color = ZiroTextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!backHidden) {
            BarBackControl(collapse, statusDp, onBack)
            if (onMore != null) BarMoreControl(collapse, statusDp, onMore)
        }
        if (onPlay != null) {
            val radius = with(density) { (PLAY_CONTROL / 2).toPx() }
            PlaylistPlayCircle(
                playing = playing,
                modifier = Modifier
                    .offset {
                        val y = collapse.playY()
                        val center = collapse.playCenter
                        if (y == null || !center.isSpecified) IntOffset(0, -100_000)
                        else IntOffset((center.x - radius).roundToInt(), (y - radius).roundToInt())
                    }
                    .then(
                        if (playShown) {
                            Modifier
                                .semantics {
                                    contentDescription = Lang.t(if (playing) "Pause" else "Play")
                                    role = Role.Button
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onPlay,
                                )
                        } else {
                            Modifier
                        },
                    ),
            )
        }
    }
}

/** The same bar for a list whose [palette] and [playing] change while it is open: only the bar runs again then. */
@Composable
internal fun PlaylistTopBar(
    collapse: PlaylistCollapse,
    title: String,
    palette: State<CoverPaletteColors>,
    playing: State<Boolean>,
    onBack: () -> Unit,
    onPlay: (() -> Unit)?,
    onMore: (() -> Unit)? = null,
    barGradient: Pair<Color, Color>? = null,
) = PlaylistTopBar(collapse, title, palette.value, playing.value, onBack, onPlay, onMore, barGradient)

/**
 * The options control at the top right: three dots on the same round shade as the back control.
 * It fades out ([PlaylistCollapse.moreAlpha]) as the header's play control comes up to the bar,
 * and takes no taps once it is mostly faded.
 */
@Composable
private fun BarMoreControl(collapse: PlaylistCollapse, statusDp: Dp, onMore: () -> Unit) {
    val tappable by remember(collapse) { derivedStateOf { collapse.moreAlpha() > 0.5f } }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
        Box(
            modifier = Modifier
                .offset { IntOffset(0, (collapse.backOffset() ?: 0f).roundToInt()) }
                .padding(end = 11.dp, top = statusDp + 5.dp)
                .size(48.dp)
                .graphicsLayer { alpha = collapse.moreAlpha() }
                .then(
                    if (tappable) {
                        Modifier
                            .semantics {
                                contentDescription = Lang.t("More options")
                                role = Role.Button
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onMore,
                            )
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .graphicsLayer { alpha = collapse.shade() }
                    .background(Color.Black.copy(alpha = 0.3f), CircleShape),
            )
            Icon(
                painter = painterResource(id = R.drawable.ic_dots),
                contentDescription = null,
                tint = ZiroTextPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * The screen's one back control: an arrow on a round shade, centred where the header's back row
 * leaves room for it. The shade gives the arrow contrast over the cover's colours and fades out
 * as the bar settles ([PlaylistCollapse.shade]). It moves with the header while the bar is held
 * back ([PlaylistCollapse.backOffset]).
 */
@Composable
private fun BarBackControl(collapse: PlaylistCollapse, statusDp: Dp, onBack: () -> Unit) {
    Box(
        modifier = Modifier
            .offset { IntOffset(0, (collapse.backOffset() ?: 0f).roundToInt()) }
            // Centred 35 dp from the edge, in the middle of the 58 dp row under the status bar.
            .padding(start = 11.dp, top = statusDp + 5.dp)
            .size(48.dp)
            .semantics {
                contentDescription = Lang.t("Back")
                role = Role.Button
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onBack,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .graphicsLayer { alpha = collapse.shade() }
                .background(Color.Black.copy(alpha = 0.3f), CircleShape),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = null,
            tint = ZiroTextPrimary,
            modifier = Modifier.size(27.dp),
        )
    }
}

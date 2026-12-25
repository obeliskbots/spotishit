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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.HomeCache
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.drive.DriveBlue
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.BlurredCover
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.vibes.LibraryBackdrop
import com.music.spotui.vibes.LibraryChips
import com.music.spotui.vibes.LibraryEnter
import com.music.spotui.vibes.LibraryRows
import com.music.spotui.vibes.LibraryTitle
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.rememberStrongColour

/*
 * The styles of Your Library chosen in the Customize editor: its title, chips, rows, background,
 * the shelf of pinned entries and how the entries come in.
 */

/** The colour of the title and the buttons at the top of Your Library, which stand on its backdrop. */
@Composable
internal fun libraryHeaderColour(): Color =
    if (PageStyles.current.libraryBackdrop == LibraryBackdrop.GLOW) colourOnGlow() else ZiroTextPrimary

/**
 * The title of Your Library in one of its [style]s; [size] is the size of the classic title and
 * [plain] the colour of the styles that have none of their own.
 */
@Composable
internal fun LibraryTitleText(
    style: LibraryTitle,
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 25.sp,
    align: TextAlign? = null,
    plain: Color = ZiroTextPrimary,
) {
    val accent = AppPalette
    val colour = when (style) {
        LibraryTitle.SMALL -> if (plain == ZiroTextPrimary) ZiroTextSecondary else plain
        LibraryTitle.OUTLINE -> accent
        else -> plain
    }
    val look = when (style) {
        LibraryTitle.GRADIENT -> TextStyle(brush = Brush.horizontalGradient(listOf(accent, ZiroRed)))
        LibraryTitle.GLOW -> TextStyle(color = colour, shadow = Shadow(accent, Offset.Zero, with(LocalDensity.current) { 14.dp.toPx() }))
        LibraryTitle.OUTLINE -> TextStyle(color = colour, drawStyle = with(LocalDensity.current) { Stroke(1.3.dp.toPx(), join = StrokeJoin.Round) })
        else -> TextStyle(color = colour)
    }
    val most = size.value
    BasicText(
        if (style == LibraryTitle.SMALL) text.uppercase() else text,
        modifier = modifier,
        style = look.copy(
            fontFamily = AppTitle,
            fontSize = size,
            fontWeight = if (style == LibraryTitle.SMALL) FontWeight.Bold else FontWeight.Black,
            letterSpacing = if (style == LibraryTitle.SMALL) 1.6.sp else (-0.4).sp,
            lineHeight = size * 1.2f,
            textAlign = align ?: TextAlign.Unspecified,
        ),
        softWrap = false,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        // A long translation is set smaller before it is cut off.
        autoSize = remember(most) { TextAutoSize.StepBased((most * 0.58f).coerceAtLeast(11f).coerceAtMost(most).sp, most.sp, 0.5.sp) },
    )
}

/** The size of the page's title in [style]. */
internal fun libraryTitleSize(style: LibraryTitle): TextUnit = when (style) {
    LibraryTitle.LARGE -> 40.sp
    LibraryTitle.SMALL -> 15.sp
    else -> 25.sp
}

/** Black or white, whichever is easier to read on [fill]. */
internal fun readableOn(fill: Color): Color = if (fill.luminance() > 0.5f) Color.Black else Color.White

/**
 * The face of a filter chip of Your Library in one of its [style]s, without a tap of its own.
 * [fill] is the colour of a chosen chip in the classic style, and [leading] a picture before the text.
 */
@Composable
internal fun LibraryChipFace(
    text: String,
    selected: Boolean,
    style: LibraryChips,
    modifier: Modifier = Modifier,
    fill: Color = ZiroRed,
    edge: Color = Color.White.copy(alpha = 0.16f),
    height: Dp? = null,
    sidePadding: Dp = 14.dp,
    fontSize: TextUnit = 14.sp,
    leading: (@Composable (Color) -> Unit)? = null,
) {
    val shape = LookUi.round(24f)
    val accent = AppPalette
    val primary = ZiroTextPrimary
    val background by animateColorAsState(
        when (style) {
            LibraryChips.CLASSIC -> if (selected) fill else ZiroSurfaceRaised.copy(alpha = 0.94f)
            LibraryChips.GLASS -> primary.copy(alpha = if (selected) 0.3f else 0.1f)
            LibraryChips.OUTLINE -> accent.copy(alpha = if (selected) 0.16f else 0f)
            LibraryChips.TEXT -> Color.Transparent
        },
        tween(250), label = "chip-background",
    )
    val foreground by animateColorAsState(
        when (style) {
            LibraryChips.CLASSIC -> if (selected) readableOn(fill) else primary
            LibraryChips.GLASS -> primary
            LibraryChips.OUTLINE -> if (selected) accent else primary
            LibraryChips.TEXT -> if (selected) primary else ZiroTextSecondary
        },
        tween(220), label = "chip-text",
    )
    val line by androidx.compose.animation.core.animateFloatAsState(if (selected && style == LibraryChips.TEXT) 1f else 0f, tween(260), label = "chip-line")
    val border = when (style) {
        LibraryChips.CLASSIC -> Modifier.border(1.dp, if (selected) edge else ZiroOutline.copy(alpha = 0.62f), shape)
        LibraryChips.GLASS -> Modifier.border(1.dp, Brush.verticalGradient(listOf(primary.copy(alpha = if (selected) 0.6f else 0.34f), primary.copy(alpha = 0.06f))), shape)
        LibraryChips.OUTLINE -> Modifier.border(if (selected) 1.6.dp else 1.dp, if (selected) accent else ZiroOutline, shape)
        LibraryChips.TEXT -> Modifier
    }
    Row(
        modifier
            .then(if (height != null) Modifier.height(height) else Modifier.heightIn(min = 38.dp))
            .let { if (style == LibraryChips.TEXT) it else it.themedBackground(background, shape) }
            .then(border)
            .drawBehind {
                if (line <= 0f) return@drawBehind
                val wide = (size.width - sidePadding.toPx() * 1.1f) * line
                val thick = 3.dp.toPx()
                drawRoundRect(accent, Offset((size.width - wide) / 2, size.height - thick), Size(wide, thick), CornerRadius(thick / 2))
            }
            .padding(horizontal = if (style == LibraryChips.TEXT) sidePadding * 0.55f else sidePadding, vertical = if (height != null) 0.dp else 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading(foreground)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = foreground, fontSize = fontSize, fontWeight = if (style == LibraryChips.TEXT && selected) FontWeight.Bold else FontWeight.SemiBold)
    }
}

/**
 * What is behind Your Library: the glow of Home in the colour chosen for it, the first [cover]
 * blurred, that cover's colour, or nothing. Without a cover the glow is shown.
 */
@Composable
internal fun LibraryAmbientBackdrop(cover: String? = null) {
    val style = PageStyles.current.libraryBackdrop
    when {
        style == LibraryBackdrop.PLAIN -> Unit
        style == LibraryBackdrop.GLOW || cover == null ->
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(*homeAmbienceStops())))
        style == LibraryBackdrop.COVERS -> BlurredCover(cover, AppBackground, reach = 0.62f, Modifier.fillMaxSize())
        else -> {
            val tint = rememberStrongColour(cover, AppBackground)
            val shown by animateColorAsState(tint, tween(500), label = "library-colour")
            val page = AppBackground
            Box(Modifier.fillMaxSize().drawBehind { drawRect(Brush.verticalGradient(0f to shown, 0.24f to lerp(shown, page, 0.45f), 0.62f to page)) })
        }
    }
}

/** The sizes of one row style of the list. */
internal class RowSizes(val art: Dp, val title: TextUnit, val details: TextUnit, val above: Dp, val gap: Dp, val inside: Dp)

/** The sizes of the rows of [style]. */
internal fun rowSizes(style: LibraryRows): RowSizes = when (style) {
    LibraryRows.PLAIN -> RowSizes(LibraryListArtworkSize, 16.sp, 13.sp, 5.dp, 2.dp, 4.dp)
    LibraryRows.COMPACT -> RowSizes(38.dp, 14.5.sp, 12.sp, 3.dp, 0.dp, 4.dp)
    LibraryRows.LARGE -> RowSizes(88.dp, 18.sp, 14.sp, 6.dp, 2.dp, 4.dp)
    LibraryRows.CARDS, LibraryRows.COLOUR, LibraryRows.OUTLINE -> RowSizes(54.dp, 16.sp, 13.sp, 9.dp, 8.dp, 9.dp)
}

/** The colour of an entry whose artwork the app draws itself; null for one with a cover or none. */
private fun LibraryUiItem.drawnColour(): Color? = when ((this as? LibraryUiItem.Entry)?.value?.spotifyId) {
    HomeCache.LIKED_SONGS_ID -> Color(0xFF7447F5)
    HomeCache.DOWNLOADS_ID, HomeCache.CACHED_ID -> ZiroAccent
    HomeCache.DRIVE_ID -> DriveBlue
    else -> null
}

/** The card behind the row of [item] in the styles that have one; its cover gives the colour of [LibraryRows.COLOUR]. */
@Composable
internal fun Modifier.libraryRowCard(style: LibraryRows, item: LibraryUiItem): Modifier {
    val shape = LookUi.round(16f)
    return when (style) {
        LibraryRows.CARDS -> themedBackground(ZiroSurfaceRaised.copy(alpha = 0.72f), shape)
        LibraryRows.OUTLINE -> border(1.dp, ZiroOutline, shape)
        LibraryRows.COLOUR -> {
            val tint = rememberStrongColour(item.libraryCover(), item.drawnColour() ?: ZiroSurfaceRaised)
            val shown by animateColorAsState(tint, tween(380), label = "row-colour")
            val page = AppBackground
            background(Brush.horizontalGradient(listOf(shown, lerp(shown, page, 0.72f))), shape)
        }
        else -> this
    }
}

/** The pinned entries as a line of large covers that scrolls sideways past the edges of the list. */
@Composable
internal fun PinnedShelf(items: List<LibraryUiItem>, side: Dp, onOpen: (LibraryUiItem) -> Unit, onLongPress: (LibraryUiItem) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().layout { measurable, constraints ->
            // The line reaches over the list's own side padding to both edges of the screen.
            val more = side.roundToPx() * 2
            val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + more, maxWidth = constraints.maxWidth + more))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-side.roundToPx(), 0) }
        },
        contentPadding = PaddingValues(horizontal = side),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        flingBehavior = com.music.spotui.vibes.rememberStageFling(),
    ) {
        items(items, key = { it.stableKey }) { item ->
            AnimatedPressable(
                onClick = { onOpen(item) },
                onLongClick = { onLongPress(item) },
                label = Lang.format("Open {}", item.title),
                shape = LookUi.round(10f),
                modifier = Modifier.width(132.dp),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    LibraryArtwork(item, Modifier.fillMaxWidth().aspectRatio(1f), 10.dp, glyphSize = 40.dp, covers = PageStyles.current.libraryCovers)
                    Text(
                        Lang.name(item.title),
                        modifier = Modifier.padding(top = 7.dp, bottom = 6.dp),
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The entrance
// ---------------------------------------------------------------------------------------------

/** One run of the entrance animation, shared by the entries on the screen. */
internal class EnterMotion {
    internal val progress = Animatable(1f)
    internal var style by mutableStateOf(LibraryEnter.OFF)
    internal var running by mutableStateOf(false)
}

private const val ENTER_MS = 360
private const val ENTER_STEP_MS = 42
private const val ENTER_ITEMS = 14
private const val ENTER_TOTAL_MS = ENTER_MS + ENTER_STEP_MS * (ENTER_ITEMS - 1)
private val EnterEase = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val EnterPop = CubicBezierEasing(0.34f, 1.5f, 0.64f, 1f)

/**
 * Plays the entrance chosen in the Customize editor when the page is opened and each time the
 * editor demonstrates it. Coming back to the page from a playlist or Now Playing does not play it.
 */
@Composable
internal fun rememberEnterMotion(): EnterMotion {
    val style = PageStyles.current.enter
    val context = LocalContext.current
    var played by rememberSaveable { mutableStateOf(false) }
    val demo = CustomizeMode.enterDemo
    val motion = remember {
        EnterMotion().also {
            it.style = style
            // Set before the first frame, so the entries are not seen in place first.
            it.running = style != LibraryEnter.OFF && !played && !Vibes.reducedMotion(context)
        }
    }
    val firstDemo = remember { demo }
    LaunchedEffect(demo) {
        motion.style = style
        if (demo != firstDemo) motion.running = style != LibraryEnter.OFF
        played = true
        if (!motion.running) return@LaunchedEffect
        try {
            motion.progress.snapTo(0f)
            motion.progress.animateTo(1f, tween(ENTER_TOTAL_MS, easing = LinearEasing))
        } finally {
            motion.running = false
        }
    }
    return motion
}

/** Moves the entry at [place], counted from the top of the screen, as [motion] asks. */
internal fun Modifier.enters(motion: EnterMotion, place: () -> Int): Modifier {
    if (!motion.running) return this
    return graphicsLayer {
        val at = place().coerceIn(0, ENTER_ITEMS - 1)
        // Before the run starts the value is still 1 from the last one; running with 1 means not started.
        val time = (if (motion.progress.isRunning || motion.progress.value < 1f) motion.progress.value else 0f) * ENTER_TOTAL_MS
        val part = ((time - at * ENTER_STEP_MS) / ENTER_MS).coerceIn(0f, 1f)
        val e = EnterEase.transform(part)
        alpha = (part * 2.2f).coerceAtMost(1f)
        when (motion.style) {
            LibraryEnter.RISE -> translationY = 56.dp.toPx() * (1f - e)
            LibraryEnter.SLIDE -> translationX = 120.dp.toPx() * (1f - e)
            LibraryEnter.POP -> {
                val s = 0.55f + 0.45f * EnterPop.transform(part)
                scaleX = s
                scaleY = s
            }
            LibraryEnter.FLIP -> {
                rotationX = -82f * (1f - e)
                cameraDistance = 14f * density
            }
            LibraryEnter.OFF -> alpha = 1f
        }
    }
}

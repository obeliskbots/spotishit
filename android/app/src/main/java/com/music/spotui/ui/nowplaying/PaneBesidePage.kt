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

package com.music.spotui.ui.nowplaying

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.play.SearchOverlay
import com.music.spotui.ui.screens.CanvasPreload
import com.music.spotui.ui.screens.PlayerPull
import com.music.spotui.ui.screens.PlayerScreen
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.window.LocalPageWidth
import com.music.spotui.ui.window.PaneGap
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.LocalNoticePill
import com.music.spotui.update.NoticePillState
import com.music.spotui.vibes.VibeLayer
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.Where
import kotlin.math.roundToInt

private const val MOVE_MS = 300
private val PaneShape = RoundedCornerShape(16.dp)

/**
 * The [page] and, in a window with room for it, Now Playing ([pane]) beside it or over it.
 *
 * The pane is composed once for both of its sizes, so nothing on it starts anew when the listener
 * enlarges it. The page is laid out anew only when the pane opens, closes or changes its size, not
 * while it moves.
 */
@Composable
internal fun PaneBesidePage(
    nav: NavController,
    windowWidth: Dp,
    pane: @Composable () -> Unit,
    page: @Composable BoxScope.() -> Unit,
) {
    val layout = windowLayout()
    NowPlayingPane.Follow(nav, layout.hasPane)
    val shown = layout.hasPane && NowPlayingPane.shown
    val enlarged by animateFloatAsState(
        if (NowPlayingPane.enlarged) 1f else 0f,
        tween(MOVE_MS, easing = FastOutSlowInEasing),
        label = "Now Playing pane",
    )
    // The lyrics fill the window at once, as they do on a phone.
    val covering = remember { { if (NowPlayingPane.lyrics) 1f else enlarged } }
    val covered by remember { derivedStateOf { NowPlayingPane.shown && covering() == 1f && !PlayerPull.pulled } }

    LaunchedEffect(shown, NowPlayingPane.fillsWindow, layout) { SearchOverlay.paneMoved() }

    BackFromFirstPage(nav, enabled = shown && !NowPlayingPane.fillsWindow)

    val sides = sideBars().asPaddingValues()
    val direction = LocalLayoutDirection.current
    val start = if (layout.wide) sides.calculateStartPadding(direction) else 0.dp
    val end = when {
        !layout.wide -> 0.dp
        shown && !NowPlayingPane.enlarged -> sides.calculateEndPadding(direction) + layout.paneWidth + PaneGap * 2
        else -> sides.calculateEndPadding(direction)
    }
    CompositionLocalProvider(LocalPageWidth provides if (layout.wide) windowWidth - start - end else 0.dp) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (layout.wide) Modifier.background(AppBackground).padding(start = start, end = end) else Modifier)
                .then(if (layout.hasPane) Modifier.coveredByPane { covered } else Modifier),
            content = page,
        )
    }
    if (!layout.hasPane) return
    val away = with(LocalDensity.current) { (layout.paneWidth + PaneGap).roundToPx() }
    val towardsEnd = if (direction == LayoutDirection.Rtl) -away else away
    AnimatedVisibility(
        visible = shown,
        enter = if (NowPlayingPane.enlarged) fadeIn(tween(MOVE_MS)) else slideInHorizontally(tween(MOVE_MS)) { towardsEnd },
        exit = when {
            PlayerPull.exit() != ExitTransition.None -> PlayerPull.exit()
            NowPlayingPane.enlarged -> ExitTransition.None
            else -> slideOutHorizontally(tween(MOVE_MS)) { towardsEnd }
        },
    ) {
        DisposableEffect(Unit) {
            NowPlayingPane.seen = true
            onDispose { NowPlayingPane.seen = false }
        }
        // The lyrics handle Back themselves; see PlayerScreen.
        if (NowPlayingPane.enlarged && !NowPlayingPane.lyrics) BackHandler { NowPlayingPane.close() }
        PaneFrame(layout.paneWidth, covering, pane)
    }
}

/**
 * Lets Back close the pane when the page beside it is the first one; other pages are left first.
 * This is declared before the page, so that an open menu or search on the page is closed before it.
 */
@Composable
private fun BackFromFirstPage(nav: NavController, enabled: Boolean) {
    val current by nav.currentBackStackEntryAsState()
    BackHandler(enabled = enabled && current != null && nav.previousBackStackEntry == null) { NowPlayingPane.close() }
}

/**
 * Gives the pane its place: a card of [width] at the window's end, below the status bar and above
 * the navigation bar, or the whole window as [covering] goes from 0 to 1.
 */
@Composable
private fun PaneFrame(width: Dp, covering: () -> Float, content: @Composable () -> Unit) {
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val margins = remember(bars) { PaneMargins(bars, covering) }
    Box(
        Modifier
            .layout { measurable, constraints ->
                val direction = layoutDirection
                val left = margins.getLeft(this, direction)
                val right = margins.getRight(this, direction)
                val top = margins.getTop(this)
                val end = if (direction == LayoutDirection.Rtl) left else right
                val across = lerp(width.roundToPx(), constraints.maxWidth, covering())
                val height = (constraints.maxHeight - top - margins.getBottom(this)).coerceAtLeast(0)
                val card = measurable.measure(
                    Constraints.fixed(across, height),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    card.placeRelative(constraints.maxWidth - end - across, top)
                }
            }
            .consumeWindowInsets(margins)
            .graphicsLayer {
                shape = PaneShape
                clip = covering() < 1f
            }
            // Touches on empty places of the pane stay on it instead of reaching the page beneath.
            .pointerInput(Unit) {},
    ) { content() }
}

/** The space around the pane's card, which shrinks to nothing as the pane covers the window. */
private class PaneMargins(private val bars: WindowInsets, private val covering: () -> Float) : WindowInsets {
    private fun shrunk(space: Int): Int = (space * (1f - covering())).roundToInt()

    private fun Density.atLeastGap(inset: Int): Int = shrunk(maxOf(inset, PaneGap.roundToPx()))

    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int =
        with(density) { if (layoutDirection == LayoutDirection.Rtl) atLeastGap(bars.getLeft(this, layoutDirection)) else 0 }

    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int =
        with(density) { if (layoutDirection == LayoutDirection.Rtl) 0 else atLeastGap(bars.getRight(this, layoutDirection)) }

    override fun getTop(density: Density): Int = with(density) { atLeastGap(bars.getTop(this)) }

    override fun getBottom(density: Density): Int = with(density) { atLeastGap(bars.getBottom(this)) }
}

/**
 * Now Playing as the pane shows it. Beside a page it leaves the app's messages to the page, which
 * shows them above its bars.
 */
@Composable
internal fun NowPlayingInPane(nav: NavController, canvas: CanvasPreload) {
    val messages = LocalNoticePill.current
    val none = remember { NoticePillState() }
    CompositionLocalProvider(LocalNoticePill provides if (NowPlayingPane.fillsWindow) messages else none) {
        PlayerScreen(nav, canvas, inPane = true)
    }
}

/**
 * The falling and hanging decorations of Customize, over the part of the window they were chosen
 * for: with a pane beside the page, "Show on" can name either of the two. [onPlayer] tells whether
 * Now Playing is the current page.
 */
@Composable
internal fun BoxScope.DecorationsOverWindow(onPlayer: Boolean) {
    when (Vibes.effective.where.takeIf { beside }) {
        Where.PLAYER -> VibeLayer(onPlayer = true, Modifier.align(Alignment.TopEnd).width(paneAndGaps()))
        Where.TABS -> VibeLayer(onPlayer = false, Modifier.besidePane())
        else -> VibeLayer(onPlayer || NowPlayingPane.fillsWindow)
    }
}

private val beside: Boolean get() = NowPlayingPane.shown && !NowPlayingPane.fillsWindow

@Composable
private fun paneAndGaps(): Dp = windowLayout().paneWidth + PaneGap * 2

/** Leaves the place of the pane free, while it is shown beside the page, for what is drawn over the page. */
@Composable
internal fun Modifier.besidePane(): Modifier = if (beside) padding(end = paneAndGaps()) else this

/** A cutout or a system bar at the side of the window. */
@Composable
private fun sideBars(): WindowInsets =
    WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)

/** Leaves the page out of drawing, screen readers and keyboard focus while the pane [covers] it. */
private fun Modifier.coveredByPane(covers: () -> Boolean): Modifier = this
    .drawWithContent { if (!covers()) drawContent() }
    .then(if (covers()) Modifier.clearAndSetSemantics { } else Modifier)
    .focusProperties { onEnter = { if (covers()) cancelFocusChange() } }
    .focusGroup()

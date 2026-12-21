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

import android.content.Context
import android.view.View

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.PlaybackTrackInfo
import com.music.spotui.stream.SpeedCard

/**
 * Full-screen lyrics page. The lyrics are rendered by the Spicy lyrics view
 * ([SpicyHook] and [com.music.spotui.lyrics.SpicyLyrics]); the view's own close action
 * calls [onClose]. [accentColor] is accepted for call-site compatibility and is not used
 * by the shipped layout.
 */
@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
) {
    AndroidView(
        factory = SpicyHook.create(SpicyHook.MODE_CREATE, false, title, artist, album, onClose) as (Context) -> View,
        modifier = Modifier.fillMaxSize().behindNavigationButtons(),
        update = SpicyHook.create(SpicyHook.MODE_BIND, false, title, artist, album, onClose) as (View) -> Unit,
    )
}

/**
 * Lets the full-screen lyrics reach behind the system's navigation buttons. Now Playing keeps its
 * content clear of two- and three-button navigation, and the lyrics page is shown inside it, so
 * without this its background would stop above the buttons. The lyrics view keeps its own
 * controls above the buttons (SpicyLyrics.updateButtonSpace). With gesture navigation the
 * tappable inset is zero and nothing changes.
 */
@Composable
private fun Modifier.behindNavigationButtons(): Modifier {
    val buttons = WindowInsets.tappableElement
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return layout { measurable, constraints ->
        val left = buttons.getLeft(density, direction)
        val right = buttons.getRight(density, direction)
        val bottom = buttons.getBottom(density)
        if (left == 0 && right == 0 && bottom == 0 || !constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val width = constraints.maxWidth + left + right
        val height = constraints.maxHeight + bottom
        val placeable = measurable.measure(Constraints.fixed(width, height))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-left, 0) }
    }
}

/**
 * Inline lyrics card for the Now Playing scroll. The Spicy lyrics view is wrapped by the
 * track-info and speed card helpers. Tapping the card calls [onExpand].
 */
@Composable
fun InlineLyrics(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onExpand: () -> Unit,
) {
    val shown = remember { arrayOfNulls<View>(1) }
    @Suppress("UNCHECKED_CAST")
    val create = SpeedCard.factory(
        PlaybackTrackInfo.factory(
            SpicyHook.create(SpicyHook.MODE_CREATE, true, title, artist, album, onExpand),
        ),
    ) as (Context) -> View
    AndroidView(
        factory = { context -> create(context).also { shown[0] = it } },
        modifier = Modifier
            .fillMaxWidth()
            .tapsTakenByTheList { at -> NowLayout.tapHeaderAt(shown[0], at.x, at.y) },
        update = SpeedCard.update(
            PlaybackTrackInfo.update(
                SpicyHook.create(SpicyHook.MODE_BIND, true, title, artist, album, onExpand),
            ),
        ) as (View) -> Unit,
    )
}

/**
 * Calls [onTap] with the position of a tap that a scrolling parent took for itself.
 *
 * While the Now Playing list is still moving after a scroll, Compose gives the next touch to the
 * list in the first pass of the event, and the list stops; the views inside this card never see
 * the touch. When that finger lifts again without moving further than the touch slop and before
 * a long press, the position is reported here, so the card can act on a tap on one of its
 * headers. Touches the list did not take reach the views as usual and are not reported.
 */
private fun Modifier.tapsTakenByTheList(onTap: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!down.isConsumed) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if ((change.position - down.position).getDistance() > slop) return@awaitEachGesture
            if (!change.pressed) {
                if (change.uptimeMillis - down.uptimeMillis <= viewConfiguration.longPressTimeoutMillis) onTap(down.position)
                return@awaitEachGesture
            }
        }
    }
}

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

import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.PlaybackTrackInfo
import com.music.spotui.stream.SpeedCard
import com.music.spotui.ui.components.PartialAndroidView
import com.music.spotui.update.findActivity
import kotlinx.coroutines.delay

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
    // An embedded view shares its touches with whatever Compose has drawn under it, so a tap on a
    // lyric line would also press the button at that place on Now Playing. The box keeps them here.
    Box(Modifier.fillMaxSize().belowStatusBarThatStays().pointerInput(Unit) {}) {
        PartialAndroidView(
            factory = SpicyHook.create(false, title, artist, album, onClose),
            modifier = Modifier.fillMaxSize(),
            update = SpicyHook.bind(title, artist, album, onClose),
        )
    }
}

/**
 * Leaves room for a status bar that stays on screen, as it does in split screen. The lyrics hide the bar when they
 * open; they do not wait below it, so nothing moves while it leaves.
 */
@Composable
private fun Modifier.belowStatusBarThatStays(): Modifier {
    val activity = LocalContext.current.findActivity()
    var stays by remember { mutableStateOf(activity?.isInMultiWindowMode == true) }
    LaunchedEffect(Unit) {
        delay(STATUS_BAR_LEAVES_MS)
        stays = true
    }
    return if (stays) statusBarsPadding() else this
}

/** How long the system takes at most to move the status bar away. */
private const val STATUS_BAR_LEAVES_MS = 600L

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
    val create = SpeedCard.factory(
        PlaybackTrackInfo.factory(SpicyHook.create(true, title, artist, album, onExpand)),
    )
    PartialAndroidView(
        factory = { context -> create(context).also { shown[0] = it } },
        modifier = Modifier
            .fillMaxWidth()
            .tapsTakenByTheList { at -> NowLayout.tapHeaderAt(shown[0], at.x, at.y) },
        update = SpeedCard.update(
            PlaybackTrackInfo.update(SpicyHook.bind(title, artist, album, onExpand), title),
        ),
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

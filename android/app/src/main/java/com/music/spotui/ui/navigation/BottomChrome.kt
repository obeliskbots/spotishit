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

package com.music.spotui.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Holds the measured height of the bottom chrome: the mini player and the tab
 * bar together. The navigation shell reports the height after each layout pass.
 * While the bar is hidden the last height stays, so a list that was scrolled to
 * its end keeps its place when the bar returns. Scrolling screens read it through
 * [LocalBottomChrome] so their last rows can be scrolled above the bar.
 */
class BottomChromeState {
    /** The last measured height, or zero before the bar was shown. */
    var height: Dp by mutableStateOf(0.dp)
        private set

    /**
     * Height of the bar that the current page draws itself at its bottom edge while the app's own
     * bars are hidden, or zero when it has none; see [asPageBar].
     */
    var pageBar: Dp by mutableStateOf(0.dp)
        internal set

    /** Records a new measured [value]. */
    fun report(value: Dp) {
        height = value
    }
}

/**
 * The bottom chrome state of the enclosing shell. The shell provides one
 * instance; the default is an empty state that reports zero.
 */
val LocalBottomChrome = compositionLocalOf { BottomChromeState() }

/** Marks a page's own bottom bar, so the app's messages appear just above it. */
@Composable
internal fun Modifier.asPageBar(): Modifier {
    val chrome = LocalBottomChrome.current
    val density = LocalDensity.current
    DisposableEffect(chrome) { onDispose { chrome.pageBar = 0.dp } }
    return onSizeChanged { size -> chrome.pageBar = with(density) { size.height.toDp() } }
}

/**
 * Bottom space a scrolling screen adds after its content so the last item can
 * be scrolled clear of the mini player and tab bar. [extra] is added to the
 * measured height as breathing room.
 */
@Composable
fun bottomChromeInset(extra: Dp = 16.dp): Dp = LocalBottomChrome.current.height + extra

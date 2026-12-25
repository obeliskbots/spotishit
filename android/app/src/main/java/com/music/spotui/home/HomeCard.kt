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

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.window.widePageWidth
import com.music.spotui.vibes.CardSize
import com.music.spotui.vibes.PageStyles

/** The size of the cards in the sideways rows of Home: [width] includes a margin of 6 dp at each side. */
data class HomeCard(val width: Dp) {
    val cover: Dp get() = width - 12.dp

    /** Whether the cover needs the larger picture. */
    val large: Boolean get() = width >= CardSize.LARGE.width
}

/** The width of a page from which its cards are larger: the usual cover then has 200 dp. */
private val WidePage = 600.dp
private val LargerBy = 62.dp

/** The card size chosen in Customize, larger on a wide page. */
@Composable
fun homeCard(): HomeCard {
    val chosen = PageStyles.current.homeCards.width
    return HomeCard(if (widePageWidth() >= WidePage) chosen + LargerBy else chosen)
}

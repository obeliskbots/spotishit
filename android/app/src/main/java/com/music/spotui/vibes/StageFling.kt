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

import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.music.spotui.ui.components.FlingSettle
import com.music.spotui.ui.components.SettledFlingBehavior

/**
 * The fling of a list on a page the Customize editor shows at another size. At full size it is
 * [standard].
 *
 * The app keeps the size of its window while the editor draws it smaller, so a flick on it arrives
 * enlarged: at half size the list receives twice the finger's speed, and because the length of a
 * fling grows faster than its speed, the page ran several times as far as the same flick moves it
 * at full size. A fling curve for a screen denser by the same factor takes the enlarged speed and
 * covers, as drawn, the distance and the time of the usual one.
 */
internal class StageFlingBehavior(
    private val standard: FlingBehavior,
    private val density: Float,
    private val scale: () -> Float = { CustomizeMode.scale },
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val shown = scale()
        val behavior = if (shown <= 0f || shown >= 1f) {
            standard
        } else {
            SettledFlingBehavior(splineBasedDecay(Density(density / shown)), FlingSettle.SETTLE_DP * density / shown)
        }
        return with(behavior) { performFling(initialVelocity) }
    }
}

/** [standard], adapted to the size at which the Customize editor shows the app. */
@Composable
internal fun rememberStageFling(standard: FlingBehavior = ScrollableDefaults.flingBehavior()): FlingBehavior {
    val density = LocalDensity.current.density
    return remember(standard, density) { StageFlingBehavior(standard, density) }
}

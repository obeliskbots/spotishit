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
package com.music.spotui.orpheon

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.Modifier
import org.junit.Assert.assertEquals
import org.junit.Test

/** Image blocks of extensions: the picture's shape is always one the screen can lay out. */
class OrpheonBlocksTest {

    private fun ratioOf(value: Any?): Float {
        val answer = listOf(mapOf("type" to "image", "url" to "https://images.example.com/a.jpg", "ratio" to value))
        val section = OrpheonBlocks.parse(answer, OrpheonSurface.HOME).single() as OrpheonBlock.Section
        return (section.blocks.single() as OrpheonBlock.Image).ratio
    }

    /**
     * A script that divides the width of a picture by its height gets `NaN` when Spotify states
     * neither, because `null / null` is not a number in JavaScript.
     */
    @Test
    fun anImageWithoutKnownSizeGetsTheUsualShape() {
        val ratio = ratioOf(Double.NaN)
        Modifier.aspectRatio(ratio)
        assertEquals(1.78f, ratio, 0f)
    }

    @Test
    fun aStatedShapeIsKeptWithinTheLimits() {
        assertEquals(1f, ratioOf(1), 0f)
        assertEquals(3f, ratioOf(Double.POSITIVE_INFINITY), 0f)
        assertEquals(0.5f, ratioOf(0), 0f)
    }
}

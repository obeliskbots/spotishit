/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.stream

import android.app.Application
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks that the bottom bar's glass leaves the gap between the mini player and the tab bar
 * untouched: the tab bar's shadow stays below its top edge, the mini player has no shadow
 * while it sits over the tab bar, and the strip behind both starts fully transparent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LookGlassShadowTest {

    private val density = 3f

    @Test
    fun barShadowNeverReachesAboveTheBarsTopEdge() {
        val bar = RectF(40f, 600f, 1040f, 600f + 64f * density)
        for (amount in floatArrayOf(0.1f, 0.35f, 0.5f, 0.8f, 1f)) {
            val out = RectF()
            assertTrue(LookGlass.shadowRect(bar, density, amount, LookGlass.SHADOW_BELOW, out))
            val reach = LookGlass.blurReach(LookGlass.shadowBlur(density, amount))
            assertTrue("amount $amount rises ${bar.top - (out.top - reach)} px", out.top - reach >= bar.top)
            // It still shows below the bar, which is what makes the bar look raised.
            assertTrue(out.bottom > bar.bottom)
        }
    }

    @Test
    fun anAllRoundShadowWouldHaveDarkenedTheGapAboveTheBar() {
        val bar = RectF(40f, 600f, 1040f, 600f + 64f * density)
        val out = RectF()
        assertTrue(LookGlass.shadowRect(bar, density, 0.5f, LookGlass.SHADOW_ALL, out))
        val reach = LookGlass.blurReach(LookGlass.shadowBlur(density, 0.5f))
        // The mini player sits 10 dp above the bar; the old shadow reached past that gap.
        assertTrue(bar.top - (out.top - reach) > 10f * density)
    }

    @Test
    fun aSurfaceTooShortToKeepItsShadowBelowGetsNone() {
        val chip = RectF(0f, 0f, 300f, 12f * density)
        assertFalse(LookGlass.shadowRect(chip, density, 1f, LookGlass.SHADOW_BELOW, RectF()))
    }

    @Test
    fun noShadowModeOrZeroAmountDrawsNothing() {
        val r = RectF(0f, 0f, 900f, 200f)
        assertFalse(LookGlass.shadowRect(r, density, 0.6f, LookGlass.SHADOW_NONE, RectF()))
        assertFalse(LookGlass.shadowRect(r, density, 0f, LookGlass.SHADOW_ALL, RectF()))
    }

    @Test
    fun miniPlayerHasNoShadowWhileTheTabBarIsUnderIt() {
        assertEquals(LookGlass.SHADOW_NONE, LookUi.miniShadow(true))
        // In the side rail layout nothing sits under it, so it keeps its shadow.
        assertEquals(LookGlass.SHADOW_ALL, LookUi.miniShadow(false))
    }

    @Test
    fun stripStartsTransparentAndOnlyGetsDarkerDownwards() {
        for (k in floatArrayOf(0.25f, 0.6f, 1f)) {
            val alphas = LookGlass.stripAlphas(k)
            assertEquals(0f, alphas.first(), 0f)
            for (i in 1 until alphas.size) assertTrue(alphas[i] >= alphas[i - 1])
            assertEquals(0.88f * k, alphas.last(), 1e-6f)
        }
    }

    @Test
    fun glassScaleUsesQuarterResolutionForFrostedPresets() {
        assertEquals(0.25f, LookGlass.glassScale(10f), 0f)
        assertEquals(0.25f, LookGlass.glassScale(26f), 0f)
        assertEquals(0.5f, LookGlass.glassScale(4f), 0f)
        assertEquals(1f, LookGlass.glassScale(0f), 0f)
    }

    @Test
    fun hidingChromeOrTrimmingMemoryReleasesGlassState() {
        LookUi.chromeVisible(true)
        LookUi.backdropLive = true
        LookUi.chromeVisible(false)
        assertFalse(LookUi.backdropLive)
        LookUi.chromeVisible(true)
        LookUi.trimMemory()
        assertFalse(LookUi.backdropLive)
    }
}

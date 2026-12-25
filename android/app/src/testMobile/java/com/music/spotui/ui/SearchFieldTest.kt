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

package com.music.spotui.ui

import android.app.Application
import android.graphics.Bitmap
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.screens.SearchStickyBar
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search field in the styles that draw surfaces as glass or as an outline. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SearchFieldTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        Looks.prefs(app).edit().clear().commit()
        LookUi.init(app)
    }

    @Test
    fun itsEdgeIsDrawnAllTheWayRound() {
        ThemeStore.init(app)
        val solid = draw(surfaces = 0f)
        val rim = rim(solid)
        assertTrue("the solid field is drawn", rim.size > 2 * WIDTH - 100)
        for ((name, surfaces) in listOf("glass" to 1f, "outline" to 2f)) {
            val drawn = draw(surfaces)
            val missing = rim.count { (x, y) -> !near(drawn, x, y) }
            assertTrue("$name: $missing of ${rim.size} points of the edge are not drawn", missing == 0)
        }
    }

    private fun draw(surfaces: Float): Bitmap {
        Looks.save(app, Looks.preset(0).set(Looks.SURFACES, surfaces).set(Looks.CORNERS, 2.2f))
        LookUi.init(app)
        return PhoneWindow(WIDTH, 200).open({ SearchStickyBar("", onOpenOverlay = {}) {} }) { picture() }
    }

    /** The points of [solid] where the field borders on the page. */
    private fun rim(solid: Bitmap): List<Pair<Int, Int>> = buildList {
        fun page(x: Int, y: Int) = solid.getPixel(x, y) == solid.getPixel(0, 0)
        for (y in 1 until solid.height - 1) for (x in 1 until solid.width - 1) {
            if (!page(x, y) && (page(x - 1, y) || page(x + 1, y) || page(x, y - 1) || page(x, y + 1))) add(x to y)
        }
    }

    /** True when [bitmap] shows more than the page at ([x], [y]) or within two pixels of it. */
    private fun near(bitmap: Bitmap, x: Int, y: Int): Boolean = (-2..2).any { dy ->
        (-2..2).any { dx -> bitmap.getPixel(x + dx, y + dy) != bitmap.getPixel(0, 0) }
    }

    private companion object {
        const val WIDTH = 360
    }
}

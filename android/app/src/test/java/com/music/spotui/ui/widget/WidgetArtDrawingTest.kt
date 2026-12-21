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

package com.music.spotui.ui.widget

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Checks that the widgets' processed bitmaps are limited to those of the latest complete drawing,
 * so the covers of earlier tracks are not kept while the app stays in use.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class WidgetArtDrawingTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        WidgetArt.clearMemory()
    }

    @After
    fun tearDown() {
        WidgetArt.endDrawing(complete = false)
        WidgetArt.clearMemory()
    }

    /** A small stored cover in [color], written once per colour. */
    private fun cover(color: Int): File {
        val file = File(context.cacheDir, "drawing-test-${Integer.toHexString(color)}.jpg")
        if (!file.isFile) {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        return file
    }

    private fun art(color: Int) = WidgetArt.rounded(cover(color), 32, 4f)

    @Test
    fun aCompleteDrawingKeepsOnlyTheBitmapsItUsed() {
        WidgetArt.beginDrawing()
        val current = art(Color.RED)
        val earlier = art(Color.BLUE)
        WidgetArt.endDrawing(complete = true)

        WidgetArt.beginDrawing()
        assertSame(current, art(Color.RED))
        WidgetArt.endDrawing(complete = true)

        assertSame(current, art(Color.RED))
        assertNotSame(earlier, art(Color.BLUE))
    }

    @Test
    fun aDrawingThatStoppedEarlyKeepsEverything() {
        WidgetArt.beginDrawing()
        val first = art(Color.RED)
        val second = art(Color.BLUE)
        WidgetArt.endDrawing(complete = true)

        WidgetArt.beginDrawing()
        art(Color.RED)
        WidgetArt.endDrawing(complete = false)

        assertSame(first, art(Color.RED))
        assertSame(second, art(Color.BLUE))
    }

    @Test
    fun drawingOutsideACompleteDrawingDropsNothing() {
        val single = art(Color.GREEN)
        WidgetArt.endDrawing(complete = true)
        assertSame(single, art(Color.GREEN))
    }
}

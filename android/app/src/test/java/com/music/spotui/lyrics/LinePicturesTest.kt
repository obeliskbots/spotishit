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

package com.music.spotui.lyrics

import android.app.Application
import android.graphics.Canvas
import android.graphics.RenderNode
import android.view.View
import android.widget.FrameLayout
import com.music.spotui.lyrics.SpicyNativeMotion.LineData
import com.music.spotui.lyrics.SpicyNativeMotion.RowKind
import com.music.spotui.lyrics.SpicyNativeMotion.RowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The recorded lines of the Classic lyrics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinePicturesTest {
    private val rows = List(4) { index ->
        RowState(LineData("Line $index", "", 0L, 1L, false, emptyList(), emptyList()), index, RowKind.LEAD, 1L, false).apply {
            top = index * 100f
            height = 80f
        }
    }
    private val recorded = mutableListOf<RowState>()
    private var framesAsked = 0
    private val parent = object : FrameLayout(RuntimeEnvironment.getApplication()) {
        override fun onDescendantInvalidated(child: View, target: View) {
            framesAsked++
        }
    }
    private val view = View(parent.context).also { parent.addView(it) }
    private val pictures = LinePictures(view, object : LinePictures.Lines {
        override fun draw(canvas: Canvas, row: RowState) {
            recorded += row
        }

        override fun look(row: RowState) = LinePictures.mix(1L, row.opacity)
        override fun margin() = 10
    })

    private fun recordView(shown: List<RowState>) {
        val canvas = RenderNode("view").apply { setPosition(0, 0, 400, 800) }.beginRecording()
        pictures.begin()
        shown.forEach { pictures.draw(canvas, it) }
        pictures.end()
    }

    @Test
    fun onlyALineThatChangedIsRecordedAgain() {
        recordView(rows)
        assertEquals(rows, recorded)
        recorded.clear()

        framesAsked = 0
        rows[2].opacity = 0.9f
        assertTrue(pictures.showChanges())
        assertEquals(listOf(rows[2]), recorded)
        assertEquals(1, framesAsked)

        // Nothing moved since: no line is recorded and no frame is asked for.
        assertTrue(pictures.showChanges())
        recordView(rows)
        assertEquals(1, recorded.size)
        assertEquals(1, framesAsked)
    }

    @Test
    fun aLineThatIsNoLongerShownIsLetGo() {
        recordView(rows)
        recordView(rows.drop(1))
        recorded.clear()
        rows.forEach { it.opacity = 0.2f }
        pictures.showChanges()
        assertEquals(rows.drop(1).toSet(), recorded.toSet())
        assertEquals(3, recorded.size)
    }

    @Test
    fun theViewRecordsItselfWhenThereAreNoLines() {
        assertFalse(pictures.showChanges())
        recordView(rows)
        pictures.clear()
        assertFalse(pictures.showChanges())
        assertEquals(0, framesAsked)
    }
}

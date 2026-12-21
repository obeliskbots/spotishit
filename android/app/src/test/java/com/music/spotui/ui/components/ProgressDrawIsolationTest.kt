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
package com.music.spotui.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.music.spotui.home.PlayedProgressLine
import com.music.spotui.home.SeekLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Verifies that 1 s playback progress ticks invalidate only the draw phase of the mini-player
 * progress bar, the Home Now Playing hairline and the minimal player seek bar, causing zero
 * recompositions and zero re-layouts of their host containers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProgressDrawIsolationTest {

    @Test
    fun progressTicksDoNotRecomposeOrRelayoutProgressBars() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity)
        val progress = mutableFloatStateOf(0.1f)
        var hostCompositions = 0
        var layoutPasses = 0

        view.setContent {
            hostCompositions++
            CompositionLocalProvider(LocalDensity provides Density(3f, 1f)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onPlaced { layoutPasses++ },
                ) {
                    MiniProgress(
                        progressProvider = { progress.floatValue },
                        onProgressChange = { progress.floatValue = it },
                        onSeekFinished = {},
                    )
                    PlayedProgressLine(fractionProvider = { progress.floatValue })
                    SeekLine(fractionProvider = { progress.floatValue }, onSeek = {})
                }
            }
        }

        val width = 900
        activity.setContentView(view, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        val looper = shadowOf(activity.mainLooper)
        looper.idleFor(Duration.ofMillis(100))

        fun drawFrame(): Bitmap {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val height = view.measuredHeight.coerceAtLeast(1)
            view.layout(0, 0, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(0xFF000000.toInt())
            view.draw(canvas)
            return bitmap
        }

        val before = drawFrame()
        assertEquals(1, hostCompositions)
        val initialLayouts = layoutPasses

        for (step in floatArrayOf(0.25f, 0.45f, 0.65f, 0.85f, 0.95f)) {
            progress.floatValue = step
            Snapshot.sendApplyNotifications()
            looper.idleFor(Duration.ofMillis(50))
        }
        val after = drawFrame()

        assertEquals("Progress ticks must not recompose the host", 1, hostCompositions)
        assertEquals("Progress ticks must not re-layout the host", initialLayouts, layoutPasses)
        assertFalse("Updated progress must draw different pixels", before.sameAs(after))

        before.recycle()
        after.recycle()
        controller.pause().stop().destroy()
    }
}

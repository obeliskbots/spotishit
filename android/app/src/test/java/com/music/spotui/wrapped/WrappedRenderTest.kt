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
package com.music.spotui.wrapped

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.replay.stats.RankedEntry
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.replay.stats.ReplaySummary
import com.music.spotui.replay.stats.ReplayYearData
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Wrapped hero artwork and full page layout under Robolectric native graphics.
 *
 * Verifies that the procedural backdrop produces a dark quiet center band framed by luminous
 * upper and lower ripples, and that the complete Compose feed measures and draws cleanly at both
 * standard and enlarged font scales. When the `WRAPPED_RENDER_OUT` environment variable is set to
 * a directory path, PNG snapshots are written there for visual comparison against the reference.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WrappedRenderTest {

    private fun samplePlaylists(): List<WrappedPlaylist> = listOf(
        WrappedPlaylist("mine", "Your Top Songs 2026", "", yours = true),
        WrappedPlaylist("global", "Top Tracks of 2026 Global", "", yours = false),
        WrappedPlaylist("artists", "Top Artists of 2026 Global", "", yours = false),
        WrappedPlaylist("usa", "Top Tracks of 2026 USA", "", yours = false),
        WrappedPlaylist("uk", "Top Tracks of 2026 UK", "", yours = false),
        WrappedPlaylist("au", "Top Tracks of 2026 AU", "", yours = false),
    )

    private fun sampleYearData(): ReplayYearData {
        val artists = listOf(
            RankedEntry("ANTMAG", null, null, "a1", 215 * 60_000L, 64),
            RankedEntry("MHMX", null, null, "a2", 140 * 60_000L, 42),
            RankedEntry("Daft Punk", null, null, "a3", 95 * 60_000L, 28),
            RankedEntry("bxkq", null, null, "a4", 62 * 60_000L, 19),
        )
        val albums = listOf(
            RankedEntry("Discovery", "Daft Punk", null, "alb1", 95 * 60_000L, 28),
            RankedEntry("Random Access Memories", "Daft Punk", null, "alb2", 52 * 60_000L, 14),
            RankedEntry("Homework", "Daft Punk", null, "alb3", 35 * 60_000L, 10),
        )
        val summary = ReplaySummary(
            period = ReplayPeriod.THIS_YEAR,
            label = "2026",
            totalMs = 1_420L * 60_000L,
            totalPlays = 385,
            songs = emptyList(),
            artists = artists,
            albums = albums,
            genres = emptyList(),
            hourOfDay = List(24) { 0L },
            busiestDay = "2026-11-12",
            busiestDayMs = 180 * 60_000L,
            distinctSongs = 148,
            distinctArtists = 44,
            distinctAlbums = 29,
            since = "2026-01",
        )
        return ReplayYearData(2026, summary, emptyMap(), emptyList(), null)
    }

    private fun maybeSave(bitmap: Bitmap, fileName: String) {
        val dirPath = System.getenv("WRAPPED_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        val dir = File(dirPath).apply { mkdirs() }
        FileOutputStream(File(dir, fileName)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    fun heroBackdropKeepsDarkCenterBandBetweenGlowingRipples() {
        val bmp = renderHeroBackdropBitmap(990, 605).asAndroidBitmap()
        maybeSave(bmp, "render_backdrop.png")

        fun luminance(xFrac: Float, yFrac: Float): Double {
            val px = bmp.getPixel((bmp.width * xFrac).toInt(), (bmp.height * yFrac).toInt())
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            return 0.299 * r + 0.587 * g + 0.114 * b
        }

        val centerMid = luminance(0.5f, 0.42f)
        val upperGlow = luminance(0.5f, 0.12f)
        val lowerGlow = luminance(0.5f, 0.93f)

        assertTrue("Expected quiet dark center band (< 45), got $centerMid", centerMid < 45.0)
        assertTrue("Expected luminous upper ripple (> 85), got $upperGlow", upperGlow > 85.0)
        assertTrue("Expected radiant lower ripple (> 130), got $lowerGlow", lowerGlow > 130.0)
    }

    @Test
    fun wrappedFeedRendersCleanlyInSweepSettledAndLargeFontModes() {
        val sweepBmp = renderFeedBitmap(motion = WrappedMotionState.snapshot(border = 0.42f), fontScale = 1.0f)
        val settledBmp = renderFeedBitmap(motion = WrappedMotionState.Settled, fontScale = 1.0f)
        val largeFontBmp = renderFeedBitmap(motion = WrappedMotionState.snapshot(border = 0.62f), fontScale = 1.25f)

        maybeSave(sweepBmp, "render_page_sweep.png")
        maybeSave(settledBmp, "render_page_settled.png")
        maybeSave(largeFontBmp, "render_page_large_font.png")

        assertTrue("Rendered feed height should exceed one viewport", sweepBmp.height > 1800)
        assertTrue("Settled feed should match sweep layout height", settledBmp.height == sweepBmp.height)
        assertTrue("Large font render should complete without collapsing", largeFontBmp.height >= sweepBmp.height)

        // Check that the travelling border renders brighter pixels along the card perimeter than the settled state.
        var borderDiffPixels = 0
        for (y in 450 until 1300 step 4) {
            for (x in 40 until 1040 step 4) {
                if (sweepBmp.getPixel(x, y) != settledBmp.getPixel(x, y)) borderDiffPixels++
            }
        }
        assertTrue("Expected travelling border sweep to illuminate perimeter pixels", borderDiffPixels > 40)
    }

    @Test
    fun horizontalScrollFadeSoftensLeadingAndTrailingEdges() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val composeView = ComposeView(activity)
        val density = Density(density = 2.8125f, fontScale = 1.0f)
        val scrollState = ScrollState(initial = 180)
        composeView.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .background(Color(0xFF121212)),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScrollFade(scrollState)
                            .horizontalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        repeat(6) {
                            Box(Modifier.size(144.dp).background(Color.White))
                        }
                    }
                }
            }
        }
        activity.setContentView(composeView, ViewGroup.LayoutParams(1080, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(activity.mainLooper).idle()
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val h = composeView.measuredHeight.coerceAtLeast(1)
        composeView.layout(0, 0, 1080, h)
        shadowOf(activity.mainLooper).idle()

        val bitmap = Bitmap.createBitmap(1080, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF121212.toInt())
        composeView.draw(canvas)
        controller.pause().stop().destroy()

        maybeSave(bitmap, "render_edge_fade.png")

        val midY = h / 2
        val leftOuter = (bitmap.getPixel(4, midY) ushr 16) and 0xFF
        val leftInner = (bitmap.getPixel(120, midY) ushr 16) and 0xFF
        val rightInner = (bitmap.getPixel(950, midY) ushr 16) and 0xFF
        val rightOuter = (bitmap.getPixel(1076, midY) ushr 16) and 0xFF

        assertTrue("Expected left edge to fade ($leftOuter < $leftInner)", leftOuter < 70 && leftInner > 220)
        assertTrue("Expected right edge to fade ($rightOuter < $rightInner)", rightOuter < 70 && rightInner > 220)
    }

    private fun renderFeedBitmap(motion: WrappedMotionState, fontScale: Float): Bitmap {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val composeView = ComposeView(activity)
        val density = Density(density = 2.8125f, fontScale = fontScale)
        composeView.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .background(Color(0xFF121212)),
                ) {
                    WrappedFeedContent(
                        year = 2026,
                        playlists = samplePlaylists(),
                        yearData = sampleYearData(),
                        motion = motion,
                        still = true,
                        onOpenStory = {},
                        onOpenReplay = {},
                        onOpenPlaylist = {},
                        onOpenArtist = {},
                        onOpenAlbum = {},
                    )
                }
            }
        }
        activity.setContentView(
            composeView,
            ViewGroup.LayoutParams(1080, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        shadowOf(activity.mainLooper).idle()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        composeView.measure(widthSpec, heightSpec)
        val measuredHeight = composeView.measuredHeight.coerceAtLeast(1)
        composeView.layout(0, 0, 1080, measuredHeight)
        shadowOf(activity.mainLooper).idle()

        val bitmap = Bitmap.createBitmap(1080, measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF121212.toInt())
        composeView.draw(canvas)
        controller.pause().stop().destroy()
        return bitmap
    }
}

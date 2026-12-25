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

package com.music.spotui.playlistedit

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.Shader
import android.media.ImageReader
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.music.spotui.PagePictures
import com.music.spotui.additions.EngineSongs
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.open
import com.music.spotui.ui.theme.ZiroSurface
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The Add to this playlist page as a window draws it, on a hardware canvas, which blurs what lies behind the glass. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class AddSongsPicturesTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val page = AddSongsWindow(RuntimeEnvironment.getApplication()).apply { cover = ::colours }
    private val phone = PhoneWindow(400, 780, fine = true)

    /** A colourful cover, another one for each [number]. */
    private fun colours(number: Int): String {
        val file = File(context.cacheDir, "cover$number.png")
        if (!file.exists()) {
            val hue = number * 47f % 360f
            val picture = Bitmap.createBitmap(COVER, COVER, Bitmap.Config.ARGB_8888)
            Canvas(picture).drawPaint(Paint().apply {
                val ends = intArrayOf(Color.HSVToColor(floatArrayOf(hue, 0.85f, 1f)), Color.HSVToColor(floatArrayOf((hue + 70f) % 360f, 0.8f, 0.7f)))
                shader = LinearGradient(0f, 0f, COVER.toFloat(), COVER.toFloat(), ends, null, Shader.TileMode.CLAMP)
            })
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return file.toURI().toString()
    }

    @Before
    fun realFrames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After
    fun reset() {
        RuntimeEnvironment.setFontScale(1f)
        PlaylistEdit.closeAdd()
    }

    /** As in the official app, the chips stand on the page and the songs go out of sight below them. */
    @Test
    fun theListEndsBelowTheChips() = page.open(phone) {
        fun chips(): Bitmap {
            val line = controls().filter { it.name in listOf("Songs", "Extensions") }
            val room = 7 * context.resources.displayMetrics.density.toInt()
            val top = line.minOf { it.whole.top }.toInt() - room
            return drawn(page.view).let { Bitmap.createBitmap(it, 0, top, page.view.width, line.maxOf { chip -> chip.whole.bottom }.toInt() + room - top) }
        }
        waitForCovers()
        val atRest = chips()
        scroll(120f)
        waitForCovers()
        PagePictures.save("a-songs", drawn(page.view))
        assertTrue("nothing of the songs shows between the chips", atRest.sameAs(chips()))
    }

    @Test
    fun theGlassTakesOnTheColourBehindIt() = page.open(phone) {
        /** How colourful the glass of the search field is, above its magnifier. */
        fun colour(): Float {
            val density = context.resources.displayMetrics.density
            val behind = drawn(page.view).getPixel((42 * density).toInt(), page.view.height - (52 * density).toInt())
            return FloatArray(3).also { Color.colorToHSV(behind, it) }.let { it[1] * it[2] }
        }
        press("Extensions")
        press("WebDAV")
        assertTrue(shows("Morning"))
        waitForCovers()
        val alone = colour()
        press("Morning")
        assertTrue(shows("Harbour Lights"))
        waitForCovers()
        val overCovers = colour()
        assertTrue("$alone without a cover behind it, $overCovers with one", overCovers > alone + 0.08f)
    }

    @Test
    fun theMotionOfTheTiles() = page.open(phone) {
        waitForCovers()
        startPress("Extensions")
        pass(80)
        for (frame in 1..3) {
            repeat(3) { pass(16) }
            PagePictures.save("b-extensions-$frame", drawn(page.view))
        }
        settle()
        waitForCovers()
        PagePictures.save("b-extensions-open", drawn(page.view))
    }

    @Test
    fun theListsOfAnExtension() = PagePictures.take(context, "c-lists") {
        page.open(phone) {
            press("Extensions")
            press("WebDAV")
            assertTrue(shows("Morning"))
            waitForCovers()
            drawn(page.view)
        }
    }

    @Test
    fun theNote() = PagePictures.take(context, "d-note") {
        val address = EngineSongs.youTubeAddress("video")
        val song = AddCandidate(address, "Harbour Lights", "Ada Winter", colours(3), 180_000, false, "", address)
        PhoneWindow(400, 420, fine = true).open({
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), Alignment.BottomCenter) {
                Column(Modifier.background(ZiroSurface, MenuSheetShape), horizontalAlignment = Alignment.CenterHorizontally) {
                    MenuSheetHandle()
                    OutsideSongBody(song, connected = false, onDrive = {}, onDone = {})
                }
            }
        }) {
            waitForCovers()
            picture()
        }
    }

    /** Covers are read on threads of their own. */
    private fun ShownPage.waitForCovers() = repeat(12) {
        pass(32)
        Thread.sleep(25)
    }

    /** [view] with its window's background, drawn as the system draws a window. */
    private fun drawn(view: View): Bitmap {
        val reader = ImageReader.newInstance(view.width, view.height, PixelFormat.RGBA_8888, 2)
        val renderer = HardwareRenderer().apply {
            setSurface(reader.surface)
            setLightSourceGeometry(view.width / 2f, 0f, 1200f, 1600f)
            setLightSourceAlpha(0.039f, 0.19f)
        }
        try {
            val node = RenderNode("window").apply { setPosition(0, 0, view.width, view.height) }
            view.viewTreeObserver.dispatchOnPreDraw()
            node.beginRecording().run {
                drawColor(ThemeStore.map(ThemeStore.DEFAULT[0]))
                view.draw(this)
            }
            node.endRecording()
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            return reader.acquireNextImage().use { image ->
                val plane = image.planes[0]
                Bitmap.createBitmap(plane.rowStride / plane.pixelStride, view.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
            }
        } finally {
            renderer.destroy()
            reader.close()
        }
    }

    private companion object {
        const val COVER = 144
    }
}

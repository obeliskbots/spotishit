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
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Verifies that [PartialComposeView] and [redrawnAlone] show the same picture as plain Compose. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PartialComposeViewTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val activity: ComponentActivity get() = controller.get()

    /** Frames that the test sends itself, so nothing depends on what earlier tests left on the main looper. */
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + frames)
    private val recomposer = Recomposer(scope.coroutineContext)

    @Before
    fun start() {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
    }

    @After
    fun stop() {
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
    }

    /** What [view] shows when it fills a window of [SIZE] pixels. */
    private fun picture(view: View): Bitmap {
        Snapshot.sendApplyNotifications()
        frames.sendFrame(System.nanoTime())
        shadowOf(activity.mainLooper).idle()
        val exact = View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY)
        view.measure(exact, exact)
        view.layout(0, 0, SIZE, SIZE)
        return Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun show(view: AbstractComposeView): View = view.also {
        it.setParentCompositionContext(recomposer)
        activity.setContentView(it)
    }

    @Test
    fun contentLooksTheSameAsInAComposeView() {
        val content: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().background(Color.Blue)) {
                Box(Modifier.offset(8.dp, 8.dp).size(12.dp).background(Color.Red))
            }
        }
        val plain = picture(show(ComposeView(activity).apply { setContent(content) }))
        val partial = picture(show(PartialComposeView(activity, content)))
        assertTrue(plain.sameAs(partial))
        assertEquals(Color.Red.toArgb(), partial.getPixel(10, 10))
    }

    @Test
    fun aChangeAndANewRootAreShown() {
        val colour = mutableStateOf(Color.Green)
        val large = mutableStateOf(true)
        val view = show(PartialComposeView(activity) {
            if (large.value) Box(Modifier.fillMaxSize().background(colour.value))
            else Canvas(Modifier.size(4.dp)) { drawRect(Color.Yellow) }
        })
        assertEquals(Color.Green.toArgb(), picture(view).getPixel(50, 50))

        colour.value = Color.Magenta
        assertEquals(Color.Magenta.toArgb(), picture(view).getPixel(50, 50))

        large.value = false
        assertEquals(Color.Yellow.toArgb(), picture(view).getPixel(1, 1))
    }

    @Test
    fun aPartThatIsRedrawnAloneLooksAsInAPlainLayer() {
        /** A disc that reaches 4 dp past the edges of its box. */
        fun disc(layer: Modifier): @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Canvas(Modifier.offset(20.dp, 20.dp).size(20.dp).then(layer)) {
                    drawCircle(Color.White, radius = size.minDimension / 2f + 4.dp.toPx(), center = Offset(size.width / 2f, size.height / 2f))
                }
            }
        }
        val plain = picture(show(PartialComposeView(activity, disc(Modifier.graphicsLayer()))))
        val alone = picture(show(PartialComposeView(activity, disc(Modifier.redrawnAlone(room = 5.dp)))))
        assertTrue(plain.sameAs(alone))
        assertFalse(plain.sameAs(picture(show(PartialComposeView(activity) { Box(Modifier.fillMaxSize().background(Color.Black)) }))))
    }

    private companion object {
        const val SIZE = 100
    }
}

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
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.media.ImageReader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EdgeEffect
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implements

/**
 * Verifies frame by frame, on the hardware canvas that a window uses, that a [PartialComposeView]
 * shows what a plain [ComposeView] shows, also with a [PartialAndroidView] in it. [TestWindow] stands in for the part of the system that
 * decides whether a frame is drawn, because Robolectric gives windows no surface.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34, 35], application = Application::class, shadows = [PartialComposeFramesTest.SystemEdgeEffect::class])
class PartialComposeFramesTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val activity: ComponentActivity get() = controller.get()
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + frames)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val windows = ArrayList<TestWindow>()

    @Before
    fun start() {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
    }

    @After
    fun stop() {
        windows.forEach(TestWindow::close)
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
    }

    /** What the test changes while the content is shown. */
    private class Look {
        var colour by mutableStateOf(Color.Red)
        var hasSquare by mutableStateOf(true)
        var changesOther by mutableStateOf(false)
        val other = OtherLayer()
        lateinit var embedded: ColourView

        /** How often the layer around [embedded] was recorded. */
        var recordings = 0
    }

    private fun content(look: Look, partial: Boolean = false): @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().background(Color.DarkGray)) {
            Canvas(Modifier.size(20.dp).graphicsLayer()) { drawRect(look.colour) }
            Box(Modifier.offset(20.dp).size(20.dp).graphicsLayer().then(OtherElement(look.other)))
            Canvas(Modifier.size(1.dp).graphicsLayer()) {
                if (look.changesOther) look.other.show(Color.Cyan)
            }
            val embed = { context: Context -> ColourView(context).also { look.embedded = it } }
            val place = Modifier.offset(y = 20.dp).size(20.dp).drawBehind { look.recordings++ }
            if (partial) PartialAndroidView(embed, place) else AndroidView(embed, place)
            if (look.hasSquare) {
                Box(Modifier.offset(20.dp, 20.dp).size(16.dp).graphicsLayer { shadowElevation = 3.dp.toPx(); translationX = 2.dp.toPx() }.background(Color.White))
            }
        }
    }

    private fun window(view: AbstractComposeView): TestWindow {
        view.setParentCompositionContext(recomposer)
        val holder = FrameLayout(activity)
        holder.addView(view, SIZE, SIZE)
        activity.setContentView(holder)
        layOut(holder)
        return TestWindow(holder).also { windows += it }
    }

    private fun layOut(view: View) {
        val exact = View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY)
        view.measure(exact, exact)
        view.layout(0, 0, SIZE, SIZE)
    }

    private fun publish() {
        Snapshot.sendApplyNotifications()
        frames.sendFrame(System.nanoTime())
    }

    /** The frames that [steps] leave on the screen when they are applied to the view that [create] makes. */
    private fun shown(steps: List<Step>, partial: Boolean = false, create: (@Composable () -> Unit) -> AbstractComposeView): List<IntArray> {
        val look = Look()
        val view = create(content(look, partial))
        val window = window(view)
        window.frame()
        return steps.map { step ->
            step.change(look, view, window)
            publish()
            if (view.isLayoutRequested || (view.parent as View).isLayoutRequested) layOut(view.parent as View)
            window.frame()
            window.frame()
        }
    }

    private class Step(val name: String, val change: (Look, AbstractComposeView, TestWindow) -> Unit)

    @Test
    fun everyFrameLooksAsInAComposeView() {
        val steps = listOf(
            Step("nothing changed") { _, _, _ -> },
            Step("a layer changed") { look, _, _ -> look.colour = Color.Green },
            Step("a layer changed another one while it was drawn") { look, _, _ -> look.changesOther = true },
            Step("an embedded view changed") { look, _, _ -> look.embedded.show(Color.Magenta) },
            Step("the embedded view changed again") { look, _, _ -> look.embedded.show(Color.Red) },
            Step("a part left") { look, _, _ -> look.hasSquare = false },
            Step("a part came back") { look, _, _ -> look.hasSquare = true },
            Step("the view was hidden") { look, view, _ -> view.visibility = View.INVISIBLE; look.colour = Color.Blue },
            Step("the view was shown again") { _, view, _ -> view.visibility = View.VISIBLE },
            Step("the view was moved and scaled") { _, view, _ -> view.translationX = 5f; view.scaleX = 0.5f },
            Step("the view became smaller") { _, view, _ -> view.layoutParams = FrameLayout.LayoutParams(SIZE / 2, SIZE / 2) },
            Step("the window gave up its drawings") { look, view, window -> window.release(); view.rootView.invalidate(); look.colour = Color.Yellow },
            Step("the content was made anew") { _, view, _ -> view.disposeComposition(); view.createComposition() },
            Step("the view was taken out and put back") { _, view, _ ->
                val holder = view.parent as ViewGroup
                holder.removeView(view)
                holder.addView(view, SIZE, SIZE)
            },
            Step("a layer changed at the end") { look, _, _ -> look.colour = Color.White },
        )
        val plain = shown(steps) { content -> ComposeView(activity).apply { setContent(content) } }
        val partial = shown(steps) { content -> PartialComposeView(activity, content) }
        val nested = shown(steps, partial = true) { content -> PartialComposeView(activity, content) }
        steps.forEachIndexed { index, step ->
            assertArrayEquals(step.name, plain[index], partial[index])
            assertArrayEquals("${step.name}, embedded partially", plain[index], nested[index])
        }
        assertTrue("every step but the first changes the picture", plain.zipWithNext().none { (one, next) -> one.contentEquals(next) })
    }

    /** The system draws the view itself, between two frames, for a scrolling screenshot. */
    @Test
    fun drawnBetweenFramesTheViewShowsTheLatestContent() {
        val look = Look()
        val window = window(PartialComposeView(activity, content(look)))
        window.frame()
        look.colour = Color.Green
        publish()
        assertEquals(Color.Green.toArgb(), window.paint()[INSIDE_FIRST_LAYER])
    }

    /** The saving itself: a change is taken in without a new recording of the view that holds the content. */
    @Test
    fun aChangeLeavesTheRecordingOfTheViewAsItIs() {
        val look = Look()
        val view = PartialComposeView(activity, content(look))
        val recordings = Recordings().also { view.foreground = it }
        val window = window(view)
        window.frame()
        val first = recordings.count
        for (colour in listOf(Color.Green, Color.Blue, Color.Yellow)) {
            look.colour = colour
            look.embedded.show(colour)
            publish()
            assertEquals(colour.toArgb(), window.frame()[INSIDE_FIRST_LAYER])
        }
        assertEquals(first, recordings.count)
    }

    /** A change inside an embedded view leaves the layer around that view as it is, and is shown in the same frame. */
    @Test
    fun aChangeInAnEmbeddedViewIsDrawnAlone() {
        fun recordingsFor(partial: Boolean): Int {
            val look = Look()
            val window = window(PartialComposeView(activity, content(look, partial)))
            window.frame()
            val first = look.recordings
            for (colour in listOf(Color.Green, Color.Blue, Color.Yellow)) {
                look.embedded.show(colour)
                assertEquals(colour.toArgb(), window.frame()[INSIDE_EMBEDDED_VIEW])
            }
            return look.recordings - first
        }
        assertEquals(3, recordingsFor(partial = false))
        assertEquals(0, recordingsFor(partial = true))
    }

    @Test
    fun anEmbeddedViewThatChangedWhileItWasHiddenComesBackAsItIs() {
        val look = Look()
        val window = window(PartialComposeView(activity, content(look, partial = true)))
        fun shownAfter(change: ColourView.() -> Unit): Int {
            look.embedded.change()
            return window.frame()[INSIDE_EMBEDDED_VIEW]
        }
        assertEquals(Color.Green.toArgb(), shownAfter { show(Color.Green) })
        assertEquals(Color.DarkGray.toArgb(), shownAfter { visibility = View.INVISIBLE })
        assertEquals(Color.DarkGray.toArgb(), shownAfter { show(Color.Blue) })
        assertEquals(Color.Blue.toArgb(), shownAfter { visibility = View.VISIBLE })
        assertEquals(Color.Red.toArgb(), shownAfter { show(Color.Red) })
    }

    /**
     * The renderer shows a list that is pulled past its end stretched, but not the area it takes
     * for a change inside the list. The whole view is drawn for such a change until the list is let go.
     */
    @Test
    fun aChangeInAPulledListDrawsTheWholeView() {
        val look = Look()
        val view = PartialComposeView(activity) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Canvas(Modifier.size(20.dp).redrawnAlone()) { drawRect(look.colour) }
                Spacer(Modifier.size(200.dp))
            }
        }
        val recordings = Recordings().also { view.foreground = it }
        val window = window(view)
        fun recordingsFor(change: () -> Unit): Int {
            window.frame()
            val before = recordings.count
            change()
            publish()
            window.frame()
            return recordings.count - before
        }
        assertEquals("at rest", 0, recordingsFor { look.colour = Color.Green })
        view.touch(MotionEvent.ACTION_DOWN, 5f)
        for (y in 1..6) recordingsFor { view.touch(MotionEvent.ACTION_MOVE, 5f + y * 12f) }
        assertEquals("pulled and held", 1, recordingsFor { look.colour = Color.Blue })
        view.touch(MotionEvent.ACTION_UP, 77f)
        repeat(200) { recordingsFor { SystemClock.sleep(16) } }
        assertEquals("back in shape", 0, recordingsFor { look.colour = Color.Yellow })
    }

    /**
     * A list with a Compose view of its own that changes in every frame, as the lyrics card on Now
     * Playing does, gets back in shape after it was pulled past its end, so it can be tapped again.
     */
    @Test
    fun aListWithAMovingComposeViewGetsBackInShape() {
        val look = Look()
        lateinit var effect: OverscrollEffect
        val view = PartialComposeView(activity) {
            effect = rememberOverscrollEffect()!!
            LazyColumn(Modifier.fillMaxSize(), overscrollEffect = effect) {
                item { AndroidView({ context -> ComposeView(context).apply { setContent { Canvas(Modifier.size(20.dp)) { drawRect(look.colour) } } } }) }
                item { Spacer(Modifier.size(200.dp)) }
            }
        }
        val window = window(view)
        fun moveOn(frame: Int) {
            look.colour = if (frame % 2 == 0) Color.Green else Color.Blue
            publish()
            window.frame()
        }
        window.frame()
        view.touch(MotionEvent.ACTION_DOWN, 5f)
        for (y in 1..6) { view.touch(MotionEvent.ACTION_MOVE, 5f + y * 12f); moveOn(y) }
        assertTrue("pulled", effect.isInProgress)
        view.touch(MotionEvent.ACTION_UP, 77f)
        repeat(200) { frame -> SystemClock.sleep(16); moveOn(frame) }
        assertFalse("back in shape", effect.isInProgress)
    }

    /** Leaves the system's own effect in place, which Robolectric replaces by one that does nothing. */
    @Implements(EdgeEffect::class)
    class SystemEdgeEffect

    private fun View.touch(action: Int, y: Float) {
        SystemClock.sleep(16)
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, SIZE / 2f, y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    /** Counts how often the view that has it as its foreground is recorded. */
    private class Recordings : Drawable() {
        var count = 0
            private set

        override fun draw(canvas: Canvas) {
            count++
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /**
     * The window of [view]: draws a frame under the conditions of `ViewRootImpl`, which are that
     * something was reported as changed since the last one.
     */
    private class TestWindow(private val view: View) {
        private val root = view.rootView
        private val dirty = root.parent.let { window -> window.javaClass.getDeclaredField("mDirty").apply { isAccessible = true }.get(window) as Rect }
        private val reader = ImageReader.newInstance(root.width, root.height, PixelFormat.RGBA_8888, 2)
        private val renderer = HardwareRenderer().apply {
            setSurface(reader.surface)
            setLightSourceGeometry(50f, 0f, 100f, 100f)
            setLightSourceAlpha(0.1f, 0.2f)
        }
        private val node = RenderNode("window").apply { setPosition(0, 0, root.width, root.height) }
        private var last = IntArray(0)

        fun frame(): IntArray {
            view.viewTreeObserver.dispatchOnPreDraw()
            view.viewTreeObserver.dispatchOnDraw()
            if (dirty.isEmpty) return last
            dirty.setEmpty()
            return paint()
        }

        /** Draws the window whether or not something changed and returns the colours of the view. */
        fun paint(): IntArray {
            val canvas = node.beginRecording()
            try {
                root.draw(canvas)
            } finally {
                node.endRecording()
            }
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val (left, top) = IntArray(2).also(view::getLocationInWindow)
            last = reader.acquireNextImage().use { image ->
                val plane = image.planes[0]
                IntArray(SIZE * SIZE) { plane.buffer.getInt(plane.rowStride * (top + it / SIZE) + plane.pixelStride * (left + it % SIZE)) }
            }
            return last
        }

        /** What the system does when the window is stopped: every drawing is dropped. */
        fun release() = renderer.clearContent()

        fun close() {
            renderer.destroy()
            reader.close()
        }
    }

    /** A layer whose colour another one sets while it is drawn itself. */
    private class OtherLayer {
        var colour = Color.Yellow
            private set
        var node: Modifier.Node? = null

        fun show(next: Color) {
            if (next == colour) return
            colour = next
            (node as DrawModifierNode).invalidateDraw()
        }
    }

    private data class OtherElement(private val layer: OtherLayer) : ModifierNodeElement<OtherNode>() {
        override fun create() = OtherNode(layer)
        override fun update(node: OtherNode) = Unit
        override fun InspectorInfo.inspectableProperties() = Unit
    }

    private class OtherNode(private val layer: OtherLayer) : Modifier.Node(), DrawModifierNode {
        override fun onAttach() {
            layer.node = this
        }

        override fun ContentDrawScope.draw() = drawRect(layer.colour)
    }

    private class ColourView(context: Context) : View(context) {
        private val paint = Paint().apply { color = Color.Gray.toArgb() }

        fun show(next: Color) {
            paint.color = next.toArgb()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    private companion object {
        const val SIZE = 80
        const val INSIDE_FIRST_LAYER = 10 * SIZE + 10
        const val INSIDE_EMBEDDED_VIEW = 30 * SIZE + 10
    }
}

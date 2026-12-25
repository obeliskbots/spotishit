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

package com.music.spotui.ui.tv

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import java.time.Duration

/** Back on the TV returns to the page as it was left: scrolled to the same place, on the same control. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvPagesTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val canvas = Canvas(Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888))
    private lateinit var view: ComposeView
    private lateinit var pages: TvPages
    private lateinit var list: LazyListState
    private val requesters = HashMap<String, FocusRequester>()
    private var focused = ""
    private var pillsFocused = false

    @Before
    fun start() {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view = ComposeView(controller.get())
        view.setParentCompositionContext(recomposer)
        view.setContent {
            val saved = rememberSaveableStateHolder()
            pages = remember { TvPages(TvDestination.Home, saved) }
            pages.Show { page -> Rows(page) }
        }
        controller.get().setContentView(view)
        settle()
    }

    @After
    fun stop() {
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
    }

    /** A page with a header and 100 rows, which opens on its header. */
    @Composable
    private fun Rows(page: TvDestination) {
        val name = page.javaClass.simpleName
        val first = remember { FocusRequester() }
        val focus = LocalTvPageFocus.current
        LaunchedEffect(Unit) {
            // The Search page asks for its first focus a moment after it is shown.
            if (page == TvDestination.Search) delay(80)
            focus?.open { first.requestFocus() }
        }
        list = rememberLazyListState()
        Column {
            Control("$name header", Modifier.focusRequester(first))
            LazyColumn(state = list, modifier = Modifier.size(200.dp)) {
                items(100) { Control("$name row $it") }
            }
        }
    }

    @Composable
    private fun Control(name: String, modifier: Modifier = Modifier) {
        val requester = remember { FocusRequester() }
        requesters[name] = requester
        Box(
            modifier.size(40.dp).focusRequester(requester)
                .onFocusChanged { if (it.isFocused) focused = name }
                .then(rememberFocusReturn()).focusable(),
        )
    }

    private fun settle() {
        repeat(60) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            drawFrame()
        }
    }

    /** Stands in for the frames of a window; Compose measures changed parts when it is drawn. */
    private fun drawFrame() {
        view.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 600, 600)
        view.draw(canvas)
    }

    private fun act(change: () -> Unit) {
        change()
        settle()
    }

    private fun scrollTo(row: Int) = act { scope.launch { list.scrollToItem(row) } }

    @Test
    fun backReturnsToTheRowThatWasOpened() {
        assertEquals("Home header", focused)
        scrollTo(50)
        act { requesters.getValue("Home row 52").requestFocus() }
        val place = list.firstVisibleItemIndex

        act { pages.open(TvDestination.LikedSongs) }
        assertEquals("LikedSongs header", focused)
        assertEquals(0, list.firstVisibleItemIndex)

        act { pages.back() }
        assertEquals("Home row 52", focused)
        assertEquals(place, list.firstVisibleItemIndex)
        assertFalse(pages.canGoBack)
    }

    @Test
    fun backReturnsToTheControlOfAPageThatAsksForItsFirstFocusLate() {
        act { pages.startOver(TvDestination.Search) }
        assertEquals("Search header", focused)
        act { requesters.getValue("Search row 2").requestFocus() }
        act { pages.open(TvDestination.LikedSongs) }
        act { pages.back() }
        assertEquals("Search row 2", focused)
    }

    @Test
    fun movingIntoTheFilterPillsLandsOnTheSelectedOne() {
        val wide = FocusRequester()
        lateinit var focusManager: FocusManager
        act {
            view.setContent {
                focusManager = LocalFocusManager.current
                Column {
                    Box(Modifier.size(600.dp, 40.dp).focusRequester(wide).focusable())
                    Box(Modifier.onFocusChanged { pillsFocused = it.hasFocus }) {
                        TvFilterPills(listOf("All", "Songs", "Artists", "Albums"), selected = "All", onSelect = { focused = it })
                    }
                }
            }
        }
        act { wide.requestFocus() }
        act { focusManager.moveFocus(FocusDirection.Down) }
        assertTrue(pillsFocused)
        act { focusManager.moveFocus(FocusDirection.Right) }
        act { view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)) }
        act { view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)) }
        assertEquals("Songs", focused)
    }

    @Test
    fun aPageThatWasLeftOpensFromItsStartAgain() {
        act { pages.open(TvDestination.LikedSongs) }
        scrollTo(30)
        act { requesters.getValue("LikedSongs row 31").requestFocus() }
        act { pages.back() }
        act { pages.open(TvDestination.LikedSongs) }
        assertEquals("LikedSongs header", focused)
        assertEquals(0, list.firstVisibleItemIndex)

        act { pages.startOver(TvDestination.Search) }
        assertEquals("Search header", focused)
        assertFalse(pages.canGoBack)
    }
}

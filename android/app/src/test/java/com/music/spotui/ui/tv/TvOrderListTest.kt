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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.plugin.host.registry.SharedPreferencesProviderOrderingStorage
import com.music.spotui.tvsync.TvSyncApplier
import com.music.spotui.tvsync.TvSyncStore
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The source order on the TV: moved with the remote control, and kept when the phone syncs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class TvOrderListTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames)
    private val recomposer = Recomposer(scope.coroutineContext)
    private var order by mutableStateOf(listOf("a", "b", "c"))
    private lateinit var view: ComposeView

    @After
    fun stop() {
        recomposer.cancel()
        scope.cancel()
    }

    private fun show() {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view = ComposeView(controller.get())
        view.setParentCompositionContext(recomposer)
        val top = FocusRequester()
        view.setContent {
            Column {
                TvFocusPill("Top", onClick = {}, modifier = Modifier.focusRequester(top))
                TvOrderList(order.map { TvOrderItem(it, it, "") }) { from, to ->
                    if (to !in order.indices) return@TvOrderList false
                    order = order.toMutableList().apply { add(to, removeAt(from)) }
                    true
                }
            }
            LaunchedEffect(Unit) { top.requestFocus() }
        }
        controller.get().setContentView(view)
        settle()
    }

    private fun settle() {
        repeat(20) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1920, 1080)
        }
    }

    /** Presses [code] and returns whether the page used the key itself. */
    private fun press(code: Int): Boolean {
        val down = view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        val up = view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        settle()
        return down && up
    }

    @Test
    fun okPicksARowUpAndTheArrowsMoveIt() {
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("moving through the list changes nothing", listOf("a", "b", "c"), order)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(listOf("b", "a", "c"), order)
        assertTrue("the row stays held at the end of the list", press(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(listOf("b", "a", "c"), order)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("the focus went with the row", listOf("a", "c", "b"), order)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("a row that was put down stays", listOf("a", "c", "b"), order)
    }

    @Test
    fun backPutsTheRowDownAndOnlyThenLeavesThePage() {
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("Back belongs to the held row", press(KeyEvent.KEYCODE_BACK))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(listOf("a", "b", "c"), order)
        assertFalse("then it belongs to the page", press(KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun aSyncKeepsAnOrderThatWasMadeOnTheTv() {
        val context = RuntimeEnvironment.getApplication()
        val stored = context.getSharedPreferences(SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME, 0)
        TvSyncApplier.applyProviderOrder(context, mapOf("stream" to listOf("one", "two")))
        assertEquals("[\"one\",\"two\"]", stored.getString("stream", null))
        TvSyncStore.setOwnOrder(context, true)
        TvSyncApplier.applyProviderOrder(context, mapOf("stream" to listOf("two", "one")))
        assertEquals("[\"one\",\"two\"]", stored.getString("stream", null))
        TvSyncStore.setOwnOrder(context, false)
        TvSyncApplier.applyProviderOrder(context, mapOf("stream" to listOf("two", "one")))
        assertEquals("[\"two\",\"one\"]", stored.getString("stream", null))
    }
}

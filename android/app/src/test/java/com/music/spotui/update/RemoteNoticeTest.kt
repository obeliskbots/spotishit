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

package com.music.spotui.update

import android.app.Application
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.util.ReflectionHelpers

/** A message with a button on a TV, where only the remote can press it. */
@OptIn(InternalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class RemoteNoticeTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames)
    private var used = 0

    @Before
    fun start() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        ReflectionHelpers.callStaticMethod<Unit>(
            ShadowWindowManagerGlobal::class.java, "setInTouchMode", ReflectionHelpers.ClassParameter.from(Boolean::class.java, false),
        )
        // A message that an earlier test of the same process left on screen would keep these waiting.
        for (left in listOf("current", "overlay")) ReflectionHelpers.setField(AppNotice, left, null)
        ReflectionHelpers.getField<ArrayDeque<*>>(AppNotice, "waiting").clear()
        AppNotice.install(app)
        // The frames of a window of its own are the test's, because those of the app do not outlast a test.
        WindowRecomposerPolicy.setFactory {
            Recomposer(scope.coroutineContext).also { recomposer -> scope.launch { recomposer.runRecomposeAndApplyChanges() } }
        }
        controller.setup()
    }

    @After
    fun stop() {
        pass(12_000)
        controller.pause().stop().destroy()
        scope.cancel()
        WindowRecomposerPolicy.setFactory(WindowRecomposerFactory.LifecycleAware)
        ReflectionHelpers.setField(AppNotice, "installed", false)
    }

    private fun pass(ms: Long) {
        for (step in 0..ms / FRAME_MS) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
            frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
        }
    }

    private fun shown(): View? = ReflectionHelpers.getField<Any?>(AppNotice, "overlay")?.let { ReflectionHelpers.getField<View?>(it, "view") }

    private fun ask(button: String? = "Use automatic") {
        AppNotice.show("The chosen source didn't play it", AppNoticeKind.WARNING, 8_000L, button) { used++ }
        pass(50)
    }

    private fun press(key: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) shown()?.dispatchKeyEvent(KeyEvent(action, key))
        pass(1)
    }

    @Test
    fun theRemotePressesTheButton() {
        ask()
        pass(1_000)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, used)
        assertNull("the message is gone", shown())
    }

    @Test
    fun aPressThatWasMeantForThePageDoesNothing() {
        ask()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, used)
        assertTrue(shown() != null)
    }

    @Test
    fun anArrowAndBackPutTheMessageAway() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK)) {
            ask()
            pass(1_000)
            press(key)
            assertNull(shown())
            pass(1_000)
        }
        assertEquals(0, used)
    }

    @Test
    fun aMessageWithoutAButtonLeavesTheRemoteToThePage() {
        fun takesKeys() = (shown()!!.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
        ask(button = null)
        assertEquals(false, takesKeys())
        pass(12_000)
        ask()
        assertEquals(true, takesKeys())
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}

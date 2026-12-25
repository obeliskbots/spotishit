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
package com.music.spotui.ui

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.InputEvent
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Moves through a page with the keys of a keyboard, whose controls draw no focus of their own. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class FocusRingTest {
    private val phone = PhoneWindow(400, 800)
    private lateinit var activity: ComponentActivity

    @Before
    fun keyboard() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    @After
    fun finger() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

    private val ring get() = (activity.window.callback as FocusRingCallback).ring

    /** Gives [key] to [window] as the system does: what no control takes moves the focus. */
    private fun press(key: Int, window: Window = activity.window) {
        val root = window.decorView.parent
        ReflectionHelpers.callInstanceMethod<Any>(root, "windowFocusChanged", ClassParameter.from(Boolean::class.java, true))
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            ReflectionHelpers.callInstanceMethod<Any>(root, "dispatchInputEvent", ClassParameter.from(InputEvent::class.java, KeyEvent(action, key)))
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }

    private fun page(use: ShownPage.() -> Unit) = phone.open({
        activity = it
        Column(Modifier.padding(100.dp)) {
            repeat(2) { Box(Modifier.size(50.dp).clickable(remember { MutableInteractionSource() }, indication = null) {}) }
            BasicTextField("", {}, Modifier.size(50.dp))
        }
    }) {
        FocusRing.follow(activity.window)
        use()
    }

    /** 3 dp around a control of [page], below the title bar of the activity. */
    private fun around(control: Int): Rect {
        val content = IntArray(2).also(activity.findViewById<View>(android.R.id.content)::getLocationInWindow)
        return Rect(100, 100, 150, 150).apply { offset(content[0], content[1] + 50 * control); inset(-3, -3) }
    }

    @Test
    fun theRingGoesWithTheKeys() = page {
        press(KeyEvent.KEYCODE_TAB)
        assertEquals("the first control", around(control = 0), ring.place)
        press(KeyEvent.KEYCODE_TAB)
        assertEquals("the second one", around(control = 1), ring.place)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("back", around(control = 0), ring.place)
        press(KeyEvent.KEYCODE_TAB)
        press(KeyEvent.KEYCODE_TAB)
        assertTrue("a text field shows its cursor: ${ring.place}", ring.place.isEmpty)
    }

    @Test
    fun aTouchTakesItAway() = page {
        press(KeyEvent.KEYCODE_TAB)
        assertTrue(!ring.place.isEmpty)
        ring.onTouchModeChanged(true)
        assertTrue("${ring.place}", ring.place.isEmpty)
    }

    @Test
    fun aFingerNeverSeesIt() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        page {
            press(KeyEvent.KEYCODE_VOLUME_UP)
            assertTrue("${ring.place}", ring.place.isEmpty)
        }
    }

    @Test
    fun aDialogHasItsOwn() = phone.open({
        activity = it
        Dialog({}) { Box(Modifier.size(50.dp).clickable(remember { MutableInteractionSource() }, indication = null) {}) }
    }) {
        FocusRing.follow(activity.window)
        activity.window.callback.onWindowFocusChanged(false)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog().window!!
        press(KeyEvent.KEYCODE_TAB, dialog)
        val place = (dialog.callback as FocusRingCallback).ring.place
        assertTrue("$place", !place.isEmpty)
    }
}

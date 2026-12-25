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

package com.music.spotui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import com.music.spotui.power.BackgroundUse
import com.music.spotui.stream.LookGlass
import com.music.spotui.stream.Looks
import com.music.spotui.ui.components.PartialViewHost
import com.music.spotui.ui.theme.AppFonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Parts that work differently on Android 8 and 9 because a function or class of the system is missing there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28], application = Application::class)
class OlderAndroidTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    @Config(sdk = [26], application = Application::class)
    fun aProcessKeepsItsWebDataApartWithoutASystemFunction() {
        assertEquals("other folders keep their names", "fonts", AppProcess.folder("fonts"))
        assertEquals("webview", AppProcess.folder("webview"))
        AppProcess.separateWebData("spotishit_accounts")
        assertEquals("webview_spotishit_accounts", AppProcess.folder("webview"))
        assertFalse(AppProcess.isIsolated)
    }

    @Test
    fun everyFontHasAFaceInEveryWeight() {
        AppFonts.load(app)
        for (font in AppFonts.BUILT_IN) for (weight in 100..900 step 100) {
            assertNotNull("${font.id} $weight", AppFonts.face(app, font, weight))
        }
    }

    @Test
    fun aMovingViewIsDrawnAsAnyOther() {
        val content = View(app)
        val host = PartialViewHost(app, content)
        FrameLayout(app).addView(host)
        host.layout(0, 0, 10, 10)
        content.invalidate()
        host.draw(Canvas(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun glassIsDrawnWithoutABackdrop() {
        val scene = LookGlass.Scene().apply {
            look = Looks.Look("test")
            backdrop = "a class of its own that these versions do not have"
        }
        val canvas = Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))
        LookGlass.glass(canvas, scene, LookGlass.Slot(), RectF(0f, 0f, 40f, 40f), 8f)
    }

    @Test
    @Config(sdk = [26], application = Application::class)
    fun backgroundUseCannotBeRestrictedYet() = assertFalse(BackgroundUse.restricted(app))
}

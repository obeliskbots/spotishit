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
package com.music.spotui.lyrics

import android.app.Application
import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.util.SparseArray
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.music.spotui.ui.components.Haptics
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The classic lyrics page is drawn in a process of its own, which learns from the app whether it may vibrate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsVibrationTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val page = WebView(context)

    private val client = object : LyricsRemote.Client {
        override fun ready() = Unit
        override fun bridge(method: String?, text: String?, number: Double, flag: Boolean) = Unit
        override fun gone() = Unit
        override fun failed() = Unit
        override fun respond(url: String?): WebResourceResponse? = null
    }

    @Before
    fun setUp() {
        val service = Robolectric.buildService(LyricsHost::class.java).create().get()
        val sessions: SparseArray<LyricsHost.Session> = ReflectionHelpers.getField(service, "sessions")
        sessions.put(1, LyricsHost.Session(1, Binder()).also { it.web = page })
        ReflectionHelpers.setStaticField(LyricsRemote::class.java, "host", service.onBind(null))
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setStaticField(LyricsRemote::class.java, "host", null as IBinder?)
        Haptics.turn(context, true)
    }

    @Test
    fun thePageFollowsTheSwitch() {
        val frame = LyricsRemote.Frame(context, false, client)
        frame.id = 1

        Haptics.turn(context, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(page.isHapticFeedbackEnabled)

        Haptics.turn(context, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(page.isHapticFeedbackEnabled)
    }
}

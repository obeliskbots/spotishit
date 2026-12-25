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

package com.music.spotui.stream

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.music.spotui.modes.AppModes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The page that arranges Home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeLayoutPageTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @After
    fun tearDown() {
        AppModes.setModes(activity, spotify = true, local = false, chosen = false)
    }

    @Test
    fun aListenerWithoutSpotifyIsNotToldToOpenHomeFirst() {
        AppModes.setModes(activity, spotify = true, local = true)
        assertEquals("Spotify's Home was not open yet", 1, texts().count { it == HINT })
        AppModes.setModes(activity, spotify = false, local = true)
        val texts = texts()
        assertTrue("$texts", texts.contains("Home greeting") && texts.none { it == HINT || it.equals("Sections", ignoreCase = true) })
    }

    private fun texts(): List<String> {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        HomeLayout.page(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) = build.run()
            override fun content() = content
        }, "Settings")
        return content.texts().toList()
    }

    private fun View.texts(): Sequence<String> = sequence {
        if (this@texts is TextView) yield(text.toString())
        if (this@texts is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).texts())
    }

    private companion object {
        const val HINT = "Open Home once, then come back here."
    }
}

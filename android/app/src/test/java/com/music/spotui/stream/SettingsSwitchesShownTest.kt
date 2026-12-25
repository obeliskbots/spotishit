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
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The pages whose first row is their main switch show that switch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsSwitchesShownTest {
    @Test
    fun volumeLevellingCanBeSwitchedOn() = assertSwitchShown { c, host -> LevellingPage.open(c, host) }

    @Test
    fun equalizersOfDevicesCanBeSwitchedOn() = assertSwitchShown { c, host -> SavedEqualizerPages.devices(c, host) }

    @Test
    fun newReleaseMessagesCanBeSwitchedOn() = assertSwitchShown { c, host -> NewReleaseSettings.page(c, host, "Settings") }

    private fun assertSwitchShown(page: (Context, SoundSettings.Host) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(content)
        page(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) = build.run()
            override fun content() = content
        })
        val switches = content.descendants().filterIsInstance<Switch>().toList()
        assertTrue("the page has no switch", switches.isNotEmpty())
        switches.forEach { assertTrue("${it.contentDescription} is hidden", it.isShown) }
    }

    private fun ViewGroup.descendants(): Sequence<View> = sequence {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            yield(child)
            if (child is ViewGroup) yieldAll(child.descendants())
        }
    }
}

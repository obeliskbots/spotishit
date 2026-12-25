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

package com.music.spotui.ui.widget

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Like button of a widget, which a song that cannot be in Liked Songs does not have. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetLikeButtonTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    /** Reports a song as the player does, and returns whether a widget with [style] shows Like for it. */
    private fun shown(savable: Boolean, style: WidgetStyle = WidgetStyle()): Boolean {
        SpotishitWidgets.update(
            app,
            WidgetSnapshot(title = "Title", artist = "Artist", playing = true, hasPrevious = false, art = "", songId = 7, savable = savable),
        )
        return style.forSong(WidgetState.prefs(app).getBoolean(WidgetState.KEY_SAVABLE, true)).like
    }

    @Test
    fun theLikeButtonFollowsTheSong() {
        assertTrue("a song", shown(savable = true))
        assertEquals("an episode", false, shown(savable = false))
        assertTrue("a song again", shown(savable = true))
        assertEquals("switched off by the listener", false, shown(savable = true, WidgetStyle(like = false)))
    }
}

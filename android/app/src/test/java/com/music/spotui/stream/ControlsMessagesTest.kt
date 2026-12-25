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

import android.app.Application
import android.os.Looper
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.update.AppNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Checks what a gesture or button says when it cannot do what it stands for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ControlsMessagesTest {
    private val context = RuntimeEnvironment.getApplication()

    // Without an activity on screen the messages stay in the waiting list, where they can be read.
    private val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")

    @Before
    @After
    fun nothingWaits() {
        Tune.service(null)
        shadowOf(Looper.getMainLooper()).idle()
        waiting.clear()
    }

    private fun messagesOf(work: () -> Unit): List<String> {
        work()
        shadowOf(Looper.getMainLooper()).idle()
        return waiting.map { it.text }.also { waiting.clear() }
    }

    @Test
    fun likeAndShuffleSayWhenNothingPlays() {
        for (action in listOf("next", "like", "shuffle")) {
            assertEquals(action, listOf("Play something first"), messagesOf { Controls.run(context, action) })
        }
    }

    @Test
    fun aSongOutsideTheCatalogCannotBeSaved() {
        assertEquals(listOf("This song can't be saved"), messagesOf { SpotifySync.setLiked(context, 5, "", true) })
        assertEquals(
            listOf("Couldn't update Liked Songs"),
            messagesOf { SpotifySync.setLiked(context, 5, "1111111111111111111111", true) },
        )
    }
}

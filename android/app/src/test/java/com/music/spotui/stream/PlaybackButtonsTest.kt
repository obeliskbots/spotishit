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

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import com.music.spotui.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks the icons of the notification's buttons. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackButtonsTest {
    private fun button(icon: Int, name: String, action: String): CommandButton =
        CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(SessionCommand(action, Bundle.EMPTY)).build()

    private fun icons(like: Int, shuffle: Int, smart: Boolean): List<Int> = PlaybackButtons.spotify(
        listOf(
            button(like, "Like entfernen", PlaybackButtons.LIKE),
            button(shuffle, "Zufallswiedergabe an", PlaybackButtons.SHUFFLE),
        ),
        smart,
    ).map { it.iconResId }

    @Test
    fun theIconsShowTheStateInEveryLanguage() {
        assertEquals(
            listOf(R.drawable.spotishit_np_shuffle_on, R.drawable.spotishit_np_added),
            icons(CommandButton.ICON_HEART_FILLED, CommandButton.ICON_SHUFFLE_ON, smart = false),
        )
        assertEquals(
            listOf(R.drawable.spotishit_np_shuffle, R.drawable.spotishit_np_add),
            icons(CommandButton.ICON_HEART_UNFILLED, CommandButton.ICON_SHUFFLE_OFF, smart = false),
        )
        assertEquals(
            R.drawable.spotishit_np_smart_shuffle,
            icons(CommandButton.ICON_HEART_UNFILLED, CommandButton.ICON_SHUFFLE_OFF, smart = true).first(),
        )
    }
}

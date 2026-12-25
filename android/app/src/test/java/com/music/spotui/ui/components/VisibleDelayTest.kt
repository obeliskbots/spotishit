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

package com.music.spotui.ui.components

import android.app.Application
import com.music.spotui.lyrics.SpicyPerformance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Work that a hidden app leaves until it is shown again, or until music plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VisibleDelayTest {
    @After
    fun leave() = SpicyPerformance.foreground(false)

    @Test
    fun aHiddenAppWaitsUntilMusicPlays() = runBlocking {
        SpicyPerformance.foreground(false)
        val music = MutableStateFlow(false)
        val wait = launch { awaitVisibleOr(music) }
        delay(100L)
        assertTrue("it goes on while nobody needs it", wait.isActive)
        music.value = true
        withTimeout(2_000L) { wait.join() }
    }

    @Test
    fun aHiddenAppWaitsUntilItIsShown() = runBlocking {
        SpicyPerformance.foreground(false)
        val wait = launch { awaitVisibleOr(MutableStateFlow(false)) }
        delay(100L)
        assertTrue("it goes on while nobody needs it", wait.isActive)
        SpicyPerformance.foreground(true)
        withTimeout(2_000L) { wait.join() }
    }
}

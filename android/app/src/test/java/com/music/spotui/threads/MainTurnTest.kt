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

package com.music.spotui.threads

import android.app.Application
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The order in which the main thread goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainTurnTest {
    @Test
    fun goesOnAfterTheCallerAndBeforeWhatWaits() {
        val order = ArrayList<String>()
        val main = Handler(Looper.getMainLooper())
        main.post {
            main.post { order += "waited in line" }
            CoroutineScope(Dispatchers.Main.immediate).launch {
                order += "start"
                afterThisMessage()
                order += "next turn"
            }
            order += "caller"
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("start", "caller", "next turn", "waited in line"), order)
    }
}

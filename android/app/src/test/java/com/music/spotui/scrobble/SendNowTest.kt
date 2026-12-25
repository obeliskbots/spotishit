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

package com.music.spotui.scrobble

import android.app.Application
import android.os.Looper
import com.music.spotui.update.NetworkBannerState
import com.music.spotui.update.NetworkNoticeStore
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks that the page of the scrobbler hears the end of "Sending now" without a connection too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SendNowTest {
    private val before = NetworkNoticeStore.state.value

    @After
    fun connected() = NetworkNoticeStore.publish(before)

    @Test
    fun thePageIsDrawnAgainWhenThePhoneIsOffline() {
        NetworkNoticeStore.publish(NetworkBannerState(offline = true))
        Scrobbler.start(RuntimeEnvironment.getApplication())
        var changed = false
        val watcher = Scrobbler.Watcher { changed = true }
        Scrobbler.watch(watcher)
        Scrobbler.sendNow()
        val end = System.nanoTime() + 5_000_000_000L
        while (!changed && System.nanoTime() < end) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        Scrobbler.unwatch(watcher)
        assertTrue(changed)
    }
}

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
package com.music.spotui.playcount

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Checks that the play count page asks the system for the connection instead of assuming one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayCountOnlineTest {

    @Test
    fun theFirstCheckAsksTheSystemAndLaterChecksFollowTheConnection() {
        val app = RuntimeEnvironment.getApplication()
        // No answer is kept yet: that of an earlier test carries the time of that test's clock.
        ReflectionHelpers.setField(PlayCountMirror, "networkCheckedAt", -60_000L)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val connected = manager.activeNetworkInfo
        shadowOf(manager).setActiveNetworkInfo(null)
        assertFalse("no network is active", PlayCountMirror.systemOnline(app))

        shadowOf(manager).setActiveNetworkInfo(connected)
        val internet = ShadowNetworkCapabilities.newInstance()
        shadowOf(internet).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, internet)
        assertFalse("the answer is kept for a while", PlayCountMirror.systemOnline(app))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(16))
        assertTrue("the connection is back", PlayCountMirror.systemOnline(app))
    }
}

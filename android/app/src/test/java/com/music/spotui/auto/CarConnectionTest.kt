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

package com.music.spotui.auto

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that a car announcement that arrives while the playback service ends is harmless. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarConnectionTest {

    @Test
    fun anAnnouncementAfterReleaseIsIgnored() {
        val app = RuntimeEnvironment.getApplication()
        val connection = CarConnection(app) { }
        val receiver = CarConnection::class.java.getDeclaredField("receiver")
            .apply { isAccessible = true }.get(connection) as BroadcastReceiver

        // The receiver is unregistered on the background thread, so Android can still deliver an
        // announcement to it for a moment after release().
        connection.release()
        receiver.onReceive(app, Intent("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"))

        assertFalse(connection.isConnected)
    }
}

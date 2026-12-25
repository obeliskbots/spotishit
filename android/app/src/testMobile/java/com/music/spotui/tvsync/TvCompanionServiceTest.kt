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

package com.music.spotui.tvsync

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService

/** The companion service of a phone with a paired TV, when Android restarts it in the background. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvCompanionServiceTest {

    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun pairOneTv() {
        TvSyncStore.upsertPairedTv(context, PairedTv("pair", "tv", "Living room", "127.0.0.1", 1, "a2V5", 1L))
    }

    @Test
    fun `a paired phone keeps the service in the foreground`() {
        val service = Robolectric.buildService(TvCompanionService::class.java).create().get()
        assertEquals(Service.START_STICKY, service.onStartCommand(Intent(), 0, 1))
        assertTrue(shadowOf(service).isLastForegroundNotificationAttached)
        PhoneCompanionServer.stop()
    }

    @Test
    @Config(shadows = [RefusedForeground::class])
    fun `a restart that Android refuses ends the service, not the app`() {
        val service = Robolectric.buildService(TvCompanionService::class.java).create().get()
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)
        PhoneCompanionServer.stop()
    }

    /** Answers like Android 12 and later when an app in the background asks for the foreground. */
    @Implements(Service::class)
    class RefusedForeground : ShadowService() {
        @Implementation
        public override fun startForeground(id: Int, notification: Notification, type: Int) {
            throw ForegroundServiceStartNotAllowedException("startForeground() not allowed")
        }
    }
}

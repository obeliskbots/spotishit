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
package com.music.spotui.releases

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import com.music.spotui.data.api.SpotifySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The background check starts the app's process, so it is planned only while it can tell the listener something. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NewReleasesScheduleTest {
    private val app = RuntimeEnvironment.getApplication()
    private val jobs get() = app.getSystemService(JobScheduler::class.java).allPendingJobs

    @Before
    fun phoneWithNotifications() {
        assumeFalse(com.music.spotui.BuildConfig.IS_TV)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun signOut() {
        SpotifySession.changeSession(app, "", "")
    }

    @Test
    fun nothingIsPlannedWithoutAnAccount() {
        NewReleases.schedule(app)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun theCheckFollowsTheAccount() {
        SpotifySession.changeSession(app, "releases-test", "")
        NewReleases.schedule(app)
        assertEquals(6 * 3_600_000L, jobs.single().intervalMillis)

        SpotifySession.changeSession(app, "", "")
        NewReleases.schedule(app)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun blockedNotificationsTakeTheCheckBackUntilTheyAreAllowed() {
        SpotifySession.changeSession(app, "releases-test", "")
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        notifications.setNotificationsEnabled(false)
        NewReleases.schedule(app)
        assertTrue(jobs.isEmpty())

        notifications.setNotificationsEnabled(true)
        NewReleases.schedule(app)
        assertEquals(1, jobs.size)
    }
}

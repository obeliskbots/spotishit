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

package com.music.spotui.power

import android.app.ActivityManager
import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask

/** The app that was swiped away closes unless one of its pages is open again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppExitTest {
    private val manager = RuntimeEnvironment.getApplication().getSystemService(ActivityManager::class.java)

    @Test
    fun theEmptyTaskOfAFinishedPageDoesNotKeepTheApp() {
        assertFalse(AppExit.hasOpenPage(manager))
        shadowOf(manager).setAppTasks(listOf(task(pages = 0)))
        assertFalse(AppExit.hasOpenPage(manager))
        shadowOf(manager).setAppTasks(listOf(task(pages = 0), task(pages = 1)))
        assertTrue(AppExit.hasOpenPage(manager))
    }

    private fun task(pages: Int): ActivityManager.AppTask {
        val task = ShadowAppTask.newInstance()
        val info = ActivityManager.RecentTaskInfo().apply { numActivities = pages }
        Shadow.extract<ShadowAppTask>(task).setTaskInfo(info)
        return task
    }
}

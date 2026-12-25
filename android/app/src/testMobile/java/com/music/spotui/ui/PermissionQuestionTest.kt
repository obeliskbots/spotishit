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

package com.music.spotui.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import com.music.spotui.local.LocalPermissionCard
import java.time.Duration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The way to Android's question for the music on this phone, and to the settings once Android no longer asks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class PermissionQuestionTest {
    private lateinit var activity: ComponentActivity
    private val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    @Test
    fun afterOneRefusalAndroidIsAskedAgain() = card {
        press("Allow access")
        refuse(seconds = 2, mayAskAgain = true)
        assertNull("opened something else", openedPage())
        val before = question()
        press("Allow access")
        assertNotSame("nothing was asked", before, question())
        assertNull(openedPage())
    }

    @Test
    fun afterTheSecondRefusalTheNextTapOpensTheSettings() = card {
        press("Allow access")
        refuse(seconds = 2, mayAskAgain = false)
        assertNull("the settings opened although the listener has just refused", openedPage())
        press("Allow access")
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, openedPage())
    }

    /** Refused for good in an earlier run of the app: Android answers without showing its question. */
    @Test
    fun aQuestionThatAndroidDoesNotShowLeadsToTheSettingsAtOnce() = card {
        press("Allow access")
        refuse(seconds = 0, mayAskAgain = false)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, openedPage())
    }

    private fun card(use: ShownPage.() -> Unit) = PhoneWindow(411, 800).open({ shown ->
        activity = shown
        LocalPermissionCard()
    }, use)

    /** The question that waits for an answer. */
    private fun question() = shadowOf(activity).lastRequestedPermission

    /** The action of the page that was opened since the last call. Android's question counts as an activity as well. */
    private fun openedPage(): String? =
        generateSequence { shadowOf(activity).nextStartedActivity }.mapNotNull { it.action }.toList()
            .lastOrNull { it != "android.content.pm.action.REQUEST_PERMISSIONS" }

    private fun ShownPage.refuse(seconds: Long, mayAskAgain: Boolean) {
        val asked = checkNotNull(question())
        assertArrayEquals(arrayOf(permission), asked.requestedPermissions)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(permission, mayAskAgain)
        activity.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        settle()
    }
}

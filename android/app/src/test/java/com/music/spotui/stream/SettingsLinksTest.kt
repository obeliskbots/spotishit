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

import android.app.Activity
import android.app.Application
import android.view.View
import android.provider.Settings
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.SavedStateHandle
import com.music.spotui.modes.AppModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks the links on the About page, and which page Settings shows when the listener comes back to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsLinksTest {

    @Test
    fun aLinkOnADeviceWithoutABrowserDoesNotEndTheApp() {
        // From here on starting an activity that no installed app handles throws, as on a device.
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        val page = settings(SavedStateHandle(mapOf("page" to "About")))

        listOf("Website", "GitHub", "Discord").forEach { name ->
            press(page, name)
        }
    }

    @Test
    fun settingsReturnsToThePageThatWasLeft() {
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "Appearance"))), "Customize"))
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "A page that needs its parent"))), "Language"))
        assertNotNull(find(settings(SavedStateHandle()), "Language"))
    }

    /** Android can end the app while Settings is open; the page is then opened again from what was kept. */
    @Test
    fun theOpenPageIsKeptAtOnce() {
        val place = SavedStateHandle()
        press(settings(place), "Playback")
        assertNotNull(find(settings(place), "Wi-Fi quality"))

        // A page that cannot be opened by its name leads to the page above it.
        assertNotNull(find(settings(SavedStateHandle(mapOf("page" to "Equalizer", "parent" to "Sound"))), "Volume levelling"))
    }

    /** The words typed into the search are kept like the open page, until they are cleared. */
    @Test
    fun theTypedSearchIsKept() {
        val place = SavedStateHandle()
        val search = checkNotNull(field(settings(place)))
        search.setText("sleep")
        assertEquals("sleep", field(settings(place))?.text.toString())
        search.setText("")
        assertEquals("", field(settings(place))?.text.toString())
    }

    /** What onboarding asks for can be changed later: both rows show the state and open Android's page or question. */
    @Test
    fun thePermissionsOfTheFirstStartAreFoundAgain() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        while (app.nextStartedActivity != null) Unit
        press(settings(SavedStateHandle(mapOf("page" to "Battery"))), "Background use")
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app.nextStartedActivity?.action)
        press(settings(SavedStateHandle(mapOf("page" to "Controls"))), "Notifications")
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, app.nextStartedActivity?.action)
    }

    /** Without the Spotify screens there is no profile panel, so Settings leads to its pages. */
    @Test
    fun thePagesOfTheProfilePanelAreReachedWithoutSpotify() {
        val context = RuntimeEnvironment.getApplication()
        val pages = listOf("Extensions", "Listening history")
        pages.forEach { assertNull(find(settings(SavedStateHandle()), it)) }
        AppModes.setLocal(context, true)
        AppModes.setSpotify(context, false)
        try {
            pages.forEach { assertNotNull(find(settings(SavedStateHandle()), it)) }
        } finally {
            AppModes.setModes(context, spotify = true, local = false, chosen = false)
        }
    }

    private fun field(parent: ViewGroup): EditText? =
        (0 until parent.childCount).firstNotNullOfOrNull { i ->
            val child = parent.getChildAt(i)
            child as? EditText ?: (child as? ViewGroup)?.let(::field)
        }

    private fun settings(place: SavedStateHandle): ViewGroup {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return SettingsHome(activity, null, null, place).root
    }

    /** Presses the row that shows [text]. */
    private fun press(page: ViewGroup, text: String) {
        val label: View = checkNotNull(find(page, text)) { "no row $text" }
        generateSequence(label) { it.parent as? View }.first { it.isClickable }.performClick()
    }

    private fun find(parent: ViewGroup, text: String): TextView? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is TextView && child.text.toString() == text) return child
            if (child is ViewGroup) find(child, text)?.let { return it }
        }
        return null
    }
}

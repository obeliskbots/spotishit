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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What another device or a backup gets of an extension's settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionNotesTest {

    private fun settings(songs: Int, address: String = "https://music.example") = JSONObject()
        .put("address", address)
        .put("account.token", "kept")
        .apply { repeat(songs) { put("match:$it", "a note about a song") } }
        .toString()

    @Test
    fun shortSettingsAreCarriedWithTheirNotes() {
        val all = settings(songs = 100)
        assertEquals(all, ExtensionNotes.toCarry(all))
    }

    @Test
    fun theSignInOfAnExtensionWithVeryManyNotesIsStillCarried() {
        val carried = JSONObject(checkNotNull(ExtensionNotes.toCarry(settings(songs = 20_000))))
        assertEquals(setOf("address", "account.token"), carried.keys().asSequence().toSet())
        assertEquals("kept", carried.getString("account.token"))
    }

    @Test
    fun settingsThatAreTooLongWithoutNotesAreLeftOut() {
        assertNull(ExtensionNotes.toCarry(settings(songs = 0, address = "x".repeat(300_000))))
    }
}

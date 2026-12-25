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
package com.music.spotui.radio

import android.app.Application
import android.os.Looper
import com.music.spotui.di.CurrentSongState
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks what the Live radio page shows when extensions come and go, and when a list could not be loaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadioViewModelTest {
    private val context = RuntimeEnvironment.getApplication()
    private val browser = RadioDirectory.Source("com.example.radio", "Radio Browser")
    private val other = RadioDirectory.Source("com.example.other", "Other")
    private var installed = listOf<RadioDirectory.Source>()
    private val page = RadioViewModel(CurrentSongState()).apply { findSources = { installed } }

    @Test
    fun anExtensionInstalledFromThePageIsThereOnReturn() {
        page.start(context)
        assertEquals(RadioViewModel.Page.NoSource, page.page.value)

        installed = listOf(browser)
        page.start(context)
        assertEquals(browser, page.source.value)
        assertTrue(page.page.value != RadioViewModel.Page.NoSource)
    }

    @Test
    fun theChosenExtensionStaysUntilItIsRemoved() {
        installed = listOf(browser, other)
        page.start(context)
        page.choose(other)
        page.start(context)
        assertEquals(other, page.source.value)

        installed = listOf(browser)
        page.start(context)
        assertEquals(browser, page.source.value)

        installed = emptyList()
        page.start(context)
        assertNull(page.source.value)
        assertEquals(RadioViewModel.Page.NoSource, page.page.value)
    }

    @Test
    fun tryAgainOnAGenreAsksForTheGenre() {
        installed = listOf(browser)
        val asked = mutableListOf<Pair<String, String>>()
        page.findStations = { _, query, tag ->
            asked += query to tag
            Result.failure(IllegalStateException("offline"))
        }
        page.start(context)
        page.openTag("jazz")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(page.results.value!!.failed)

        page.retryResults()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("" to "jazz", "" to "jazz"), asked)
    }

    @Test
    fun aSearchGoesOnInAnotherExtensionAndEndsWithTheResults() {
        installed = listOf(browser, other)
        val asked = mutableListOf<String>()
        page.findStations = { plugin, query, _ ->
            asked += "$plugin $query"
            Result.success(emptyList())
        }
        page.start(context)
        page.search("jazz ")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        page.choose(other)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("com.example.radio jazz", "com.example.other jazz"), asked)
        assertEquals("jazz ", page.query)

        page.closeResults()
        assertEquals("", page.query)
        assertNull(page.results.value)
    }
}
